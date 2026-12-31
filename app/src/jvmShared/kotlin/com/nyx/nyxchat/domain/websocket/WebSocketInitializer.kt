package com.nyx.nyxchat.domain.websocket

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.domain.attachment.handler.IncomingAttachmentMessageHandler
import com.nyx.nyxchat.domain.attachment.handler.IncomingFetchStatusHandler
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.chat.handler.IncomingChatMessageHandler
import com.nyx.nyxchat.domain.control.handler.IncomingControlFrameHandler
import com.nyx.nyxchat.domain.control.usecase.FlushControlOutboxUseCase
import com.nyx.nyxchat.domain.group.handler.IncomingGroupMessageHandler
import com.nyx.nyxchat.domain.group.usecase.RetryPendingGroupFramesUseCase
import com.nyx.nyxchat.domain.invite.handler.IncomingInvitationHandler
import com.nyx.nyxchat.domain.invite.usecase.ResumeUnconfirmedInviteAcceptsUseCase
import com.nyx.nyxchat.domain.message.handler.IncomingDeliveredReceiptHandler
import com.nyx.nyxchat.domain.message.usecase.RetryFailedMessagesUseCase
import com.nyx.nyxchat.domain.notification.NotificationPermissionPrompter
import com.nyx.nyxchat.domain.pay.FreeMonth
import com.nyx.nyxchat.domain.pay.PaySession
import com.nyx.nyxchat.domain.push.usecase.SyncPushRegistrationUseCase
import com.nyx.nyxchat.domain.ratchet.RatchetSessions
import com.nyx.nyxchat.domain.sync.PrivacyLevelFollower
import com.nyx.nyxchat.domain.websocket.usecase.ConnectWebSocketUseCase
import com.nyx.nyxchat.domain.websocket.usecase.DisconnectWebSocketUseCase
import com.nyx.nyxchat.domain.websocket.usecase.ReadvertiseReceiveDidsUseCase
import com.nyx.nyxchat.domain.whistle.WhistleSession
import com.nyx.nyxchat.domain.whistle.handler.IncomingWhistleMessageHandler
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random
import kotlinx.coroutines.coroutineScope as childScope

/**
 * Manages WebSocket initialization based on authentication state
 * Similar to how Navia is initialized after authentication
 *
 * MainActivity builds this class at every launch, before any PIN, and a session that opens elsewhere, on the call
 * screen of a process a push started, builds it then ([AuthenticationStateManager]). The message handlers and the
 * post-connect sweeps reach the repositories and through them the encrypted database, whose
 * construction derives its key, so they come through [dagger.Lazy] and are resolved only when a
 * frame reaches a handler or an authenticated connection starts a sweep, both inside a session.
 * The auth state, the connect and disconnect use cases, the repository and the notification
 * permission prompter build no key.
 */
@Singleton
class WebSocketInitializer
@Inject
constructor(
    private val authStateManager: AuthenticationStateManager,
    private val connectWebSocketUseCase: ConnectWebSocketUseCase,
    private val disconnectWebSocketUseCase: DisconnectWebSocketUseCase,
    private val webSocketRepository: com.nyx.nyxchat.domain.repository.WebSocketRepository,
    private val incomingInvitationHandler: dagger.Lazy<IncomingInvitationHandler>,
    private val incomingChatMessageHandler: dagger.Lazy<IncomingChatMessageHandler>,
    private val incomingGroupMessageHandler: dagger.Lazy<IncomingGroupMessageHandler>,
    private val incomingWhistleMessageHandler: dagger.Lazy<IncomingWhistleMessageHandler>,
    private val incomingDeliveredReceiptHandler: dagger.Lazy<IncomingDeliveredReceiptHandler>,
    private val incomingAttachmentMessageHandler: dagger.Lazy<IncomingAttachmentMessageHandler>,
    private val incomingFetchStatusHandler: dagger.Lazy<IncomingFetchStatusHandler>,
    private val incomingControlFrameHandler: dagger.Lazy<IncomingControlFrameHandler>,
    private val retryFailedMessagesUseCase: dagger.Lazy<RetryFailedMessagesUseCase>,
    private val retryPendingGroupFramesUseCase: dagger.Lazy<RetryPendingGroupFramesUseCase>,
    private val flushControlOutboxUseCase: dagger.Lazy<FlushControlOutboxUseCase>,
    private val resumeUnconfirmedInviteAcceptsUseCase: dagger.Lazy<ResumeUnconfirmedInviteAcceptsUseCase>,
    private val readvertiseReceiveDidsUseCase: dagger.Lazy<ReadvertiseReceiveDidsUseCase>,
    private val ratchetSessions: dagger.Lazy<RatchetSessions>,
    private val syncPushRegistrationUseCase: dagger.Lazy<SyncPushRegistrationUseCase>,
    private val whistleLinks: dagger.Lazy<WhistleSession>,
    private val paySession: dagger.Lazy<PaySession>,
    private val freeMonth: dagger.Lazy<FreeMonth>,
    private val notificationPermissionPrompter: NotificationPermissionPrompter,
    @com.nyx.nyxchat.di.WebSocketScope private val coroutineScope: CoroutineScope,
    private val privacyLevel: dagger.Lazy<PrivacyLevelFollower> = dagger.Lazy { PrivacyLevelFollower.None },
) {
    companion object {
        private const val TAG = "WebSocketInitializer"
        private const val INVITATION_HANDLER_ID = "invitation_handler"
        private const val CHAT_MESSAGE_HANDLER_ID = "chat_message_handler"
        private const val GROUP_MESSAGE_HANDLER_ID = "group_message_handler"
        private const val WHISTLE_MESSAGE_HANDLER_ID = "whistle_message_handler"
        private const val DELIVERED_RECEIPT_HANDLER_ID = "delivered_receipt_handler"
        private const val ATTACHMENT_MESSAGE_HANDLER_ID = "attachment_message_handler"
        private const val FETCH_STATUS_HANDLER_ID = "fetch_status_handler"
        private const val CONTROL_FRAME_HANDLER_ID = "control_frame_handler"
        private const val RATCHET_INIT_HANDLER_ID = "ratchet_init_handler"

        /**
         * How long an authenticated connection has to hold before the outbox replays.
         *
         * Reconnects flap, and a sweep that starts against a socket which is about to drop again
         * just burns retry budget on messages that were always going to fail.
         */
        private const val OUTBOX_SWEEP_DELAY_MS = 2_000L

        /**
         * How long to let an authenticated connection settle before re-advertising every receive
         * DID.
         *
         * Shorter than the outbox delay on purpose, so the re-advertise starts before queued
         * traffic moves, while still collapsing a burst of reconnects into one run. With many
         * receive DIDs, four in flight at a time, the pass can still be running when the outbox
         * replays.
         */
        private const val READVERTISE_DELAY_MS = 500L

        /**
         * How long to let an authenticated connection settle before the push registration is
         * brought up to date. After the re-advertise starts, and long enough to collapse a burst of
         * reconnects into one push frame.
         */
        private const val PUSH_REGISTRATION_DELAY_MS = 1_000L
    }

    // Track the auth state observation job for lifecycle management
    private var authStateCollectionJob: Job? = null

    // Track the outbox replay observation job for lifecycle management
    private var outboxSweepJob: Job? = null

    // Track the receive-DID re-advertise observation job for lifecycle management
    private var readvertiseJob: Job? = null

    // Track the push registration observation jobs for lifecycle management
    private var pushRegistrationJob: Job? = null

    // True from the whistle links opening with a session until they end; read and written on the session's one path.
    @Volatile private var linksOpened = false
    private var notificationGrantJob: Job? = null

    // The handlers below await their work inline. WebSocketManager applies frames in arrival
    // order and starts the next one only once every handler has returned, which is what puts a
    // whistle accept's participant rebind ahead of the `delivered` receipt the gateway sends right
    // after it (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet"). Keep each handler's work inside the lambda so that
    // ordering holds.

    // Message handler for invitations. An INVITE-ACCEPT is applied inline like any other frame, so
    // the peer's chat messages that follow it are routed only once its conversation is ACTIVE and
    // the peer's leftover PENDING rows are gone. An INVITE drives a modal and an AUTH + ACK round
    // trip that stands apart from the order of other frames, so the handler launches that work on
    // its own scope.
    private val invitationHandler: suspend (String) -> Unit = { message ->
        incomingInvitationHandler.get().handleMessage(message)
    }

    // Message handler for chat messages
    private val chatMessageHandler: suspend (String) -> Unit = { message ->
        incomingChatMessageHandler.get().handleMessage(message)
    }

    // Message handler for group messages (invites, accepts, member updates)
    private val groupMessageHandler: suspend (String) -> Unit = { message ->
        incomingGroupMessageHandler.get().handleMessage(message)
    }

    // Message handler for the whistle handshake (accept, close)
    private val whistleMessageHandler: suspend (String) -> Unit = { message ->
        incomingWhistleMessageHandler.get().handleMessage(message)
    }

    // Message handler for delivery confirmations of our own outbound messages
    private val deliveredReceiptHandler: suspend (String) -> Unit = { message ->
        incomingDeliveredReceiptHandler.get().handleMessage(message)
    }

    // Message handler for attachment descriptors. It stores the rows and sends the receipt; the
    // downloads are only enqueued, and run outside the dispatch stage (`docs/protocols/attachments.md`, "On the device").
    private val attachmentMessageHandler: suspend (String) -> Unit = { message ->
        incomingAttachmentMessageHandler.get().handleMessage(message)
    }

    // Message handler for a whistle gateway's report on the bytes of what this device sent there
    private val fetchStatusHandler: suspend (String) -> Unit = { message ->
        incomingFetchStatusHandler.get().handleMessage(message)
    }

    // Message handler for the control frames about a chat or a message (`chat-timer`, `reaction`,
    // `message-edit`, `contact-confirm`). Database work only, applied inline like the rest.
    private val controlFrameHandler: suspend (String) -> Unit = { message ->
        incomingControlFrameHandler.get().handleMessage(message)
    }

    // Message handler for the ratchet's `init`, applied inline so the frames behind it are read
    // with the session it makes
    private val ratchetInitHandler: suspend (String) -> Unit = { message ->
        ratchetSessions.get().handleInit(message)
    }

    init {
        // Observe authentication state and manage WebSocket connection
        observeAuthenticationState()
        // Replay anything the user wrote while the connection was down
        observeConnectionForOutboxSweep()
        // Put every DID we receive on back in the mediator's routing table
        observeConnectionForReadvertise()
        // Register, refresh or unregister this install's push wakes
        observeConnectionForPushRegistration()
    }

    /**
     * Replays the outbox each time the connection becomes usable: queued group rosters, the control
     * frames owed to peers (the chat timers), then messages left in FAILED, with unconfirmed invite
     * accepts resumed alongside them. The accepts
     * are also retried for as long as the connection holds, each time one goes unconfirmed
     * ([ResumeUnconfirmedInviteAcceptsUseCase.resumeUntilCancelled]). Once the outbox has been
     * replayed, an attachment message whose replay needs a transfer job and that the sweep left
     * for the foreground is replayed each time the app becomes visible while the connection holds
     * ([RetryFailedMessagesUseCase.replayDeferredUntilCancelled], `docs/protocols/attachments.md`, "Lifetimes"), a message
     * that fails while the connection holds starts a sweep of its own
     * ([RetryFailedMessagesUseCase.sweepOnNewFailuresUntilCancelled]).
     *
     * `isConnected` means "the mediator has ACKed our AUTH", which is the first moment a send can
     * actually land. `collectLatest` plus the settle delay collapses a burst of reconnects into a
     * single sweep, and cancels every step when the connection changes again, so each connection
     * gets its own sweep. The two message outboxes refuse to run twice at once, and the accepts are serialised by the invite repository's
     * own lock. Every step swallows its own failures, so a step that goes wrong still lets the
     * others run.
     *
     * The accepts run beside the rosters rather than ahead of them: each one waits up to
     * [com.nyx.nyxchat.constants.AppConstants.WebSocket.SEND_CONFIRM_TIMEOUT_MS] for the
     * mediator's confirmation, which a device thawing with a decode backlog can use up, and a
     * roster held back that long is that long of other members' messages dropped. Nothing orders
     * an accept against the other steps: its conversation stays hidden until the accept is
     * confirmed, so no queued message can be for it.
     */
    private fun observeConnectionForOutboxSweep() {
        outboxSweepJob?.cancel()

        outboxSweepJob = coroutineScope.launch {
            // No distinctUntilChanged: isConnected is a StateFlow and already conflates repeats.
            webSocketRepository.isConnected
                .collectLatest { isAuthenticated ->
                    if (!isAuthenticated) return@collectLatest

                    // Cancelled by collectLatest if the connection changes again first.
                    delay(OUTBOX_SWEEP_DELAY_MS)
                    Logger.d(TAG, "Connection authenticated - replaying the outbox")
                    // A child scope, so collectLatest cancels the accepts with the rest. The accepts
                    // keep it open until then, retrying while the connection holds.
                    childScope {
                        // Unconfirmed accepts at once, since the scanner may already show the chat
                        // as live, but beside the rosters: one accept left waiting for its ACK must not hold
                        // them back (see above).
                        launch { resumeUnconfirmedInviteAcceptsUseCase.get().resumeUntilCancelled() }
                        // Sends what waits for a session each time one is made, for as long as the
                        // connection holds, and first tells the peers of a restored install
                        launch { runRatchetUntilCancelled() }
                        // Rosters go out as early as possible: every missing roster silently drops
                        // other members' messages at that member (an unknown group DID routes
                        // nowhere, and the frame is ACKed and lost), so each roster that lands ends
                        // that loss.
                        retryPendingGroupFramesUseCase.get()()
                        launch { sweepGroupCatchUpsUntilCancelled() }
                        // The chat timers owed to peers, small frames that settle what a chat's
                        // next message is stamped with
                        flushControlOutboxUseCase.get().atConnect()
                        retryFailedMessagesUseCase.get()()
                        // An attachment replay the sweep left for the foreground goes once the app
                        // is visible again, while the connection holds
                        launch { replayDeferredUntilCancelled() }
                        // Sends held for an update go out when the mediator takes the build again
                        launch { releaseHeldUntilCancelled() }
                        // A message that fails while the connection holds is replayed at once, not at
                        // the next reconnect
                        launch { sweepOnNewFailuresUntilCancelled() }
                        // The month's tokens are fetched in the background, a renewal after a random wait
                        launch { runPayUntilCancelled() }
                    }
                }
        }
    }

    /**
     * The ratchet's work on one connection: the flush of what waits for a session, which sweeps the
     * sessions that exist and then runs until cancelled, and also replays the queued group control
     * frames when a session appears; beside it the restore announcement (an `init {restored}` to
     * every peer this device has no session with), so the flush is subscribed before the first
     * answer to it can arrive. Every failure stays here: the connection is usable either way.
     */
    private suspend fun runRatchetUntilCancelled() {
        try {
            childScope {
                launch {
                    try {
                        ratchetSessions.get().announceRestored()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Logger.e(TAG, "Restore announcement ended: ${e.javaClass.simpleName}")
                    }
                }
                ratchetSessions.get().flushUntilCancelled { session ->
                    retryPendingGroupFramesUseCase.get()()
                    // What a held mailbox owes of its group goes on its own link
                    if (session != null) retryPendingGroupFramesUseCase.get().sessionArrived(session.first)
                    // A control frame that found no session waits for this one
                    flushControlOutboxUseCase.get().sessionReady(session)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The type only: a throwable passed to Logger skips its sanitiser.
            Logger.e(TAG, "Ratchet pass ended: ${e.javaClass.simpleName}")
        }
    }

    /** The rosters owed to members who are back after a long absence, each when its random delay is over. */
    private suspend fun sweepGroupCatchUpsUntilCancelled() {
        try {
            retryPendingGroupFramesUseCase.get().sweepWhenDue()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "Group catch-up ended: ${e.javaClass.simpleName}")
        }
    }

    /**
     * The replays of one connection that its sweep left for the app to be visible
     * ([RetryFailedMessagesUseCase.replayDeferredUntilCancelled], `docs/protocols/attachments.md`, "Lifetimes"); see
     * [observeConnectionForOutboxSweep].
     */
    private suspend fun replayDeferredUntilCancelled() {
        try {
            retryFailedMessagesUseCase.get().replayDeferredUntilCancelled()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The use case already catches per replay; this is the backstop for the sweep.
            // The type only: a throwable passed to Logger skips its sanitiser.
            Logger.e(TAG, "Deferred outbox replays ended: ${e.javaClass.simpleName}")
        }
    }

    /**
     * The release of the sends held for an update on one connection
     * ([RetryFailedMessagesUseCase.releaseHeldUntilCancelled]); see [observeConnectionForOutboxSweep].
     */
    private suspend fun releaseHeldUntilCancelled() {
        try {
            retryFailedMessagesUseCase.get().releaseHeldUntilCancelled()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The use case already catches per pass; this is the backstop for the sweep.
            // The type only: a throwable passed to Logger skips its sanitiser.
            Logger.e(TAG, "Release of the held sends ended: ${e.javaClass.simpleName}")
        }
    }

    /**
     * The sweep of a message that fails while one connection holds
     * ([RetryFailedMessagesUseCase.sweepOnNewFailuresUntilCancelled]); see [observeConnectionForOutboxSweep].
     */
    private suspend fun sweepOnNewFailuresUntilCancelled() {
        try {
            retryFailedMessagesUseCase.get().sweepOnNewFailuresUntilCancelled()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The type only: a throwable passed to Logger skips its sanitiser.
            Logger.e(TAG, "Sweep on new failures ended: ${e.javaClass.simpleName}")
        }
    }

    /** The payment engine's issue pass of one connection; a failure never ends the connection's other steps. */
    private suspend fun runPayUntilCancelled() {
        try {
            freeMonth.get().resume()
            paySession.get().run()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The type only: a throwable passed to Logger skips its sanitiser.
            Logger.e(TAG, "Token issue ended: ${e.javaClass.simpleName}")
        }
    }

    /**
     * Re-advertises every DID this device receives on each time the connection becomes usable, and
     * again each time background delivery is turned on while it holds and lists `push/1`, and once
     * a day while it stays up ([ReadvertiseReceiveDidsUseCase.readvertiseUntilCancelled]).
     *
     * The mediator keeps its DID map in its Postgres-backed store, so a route survives a mediator
     * restart (`docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle"). This pass is the safety net for the cases that still
     * lose one: a store reset, a mapping rebound to another account, or an insert that lost a race.
     * A DID the mediator cannot route stops receiving without a trace: a whistle reply or a chat
     * message is dropped mediator-side and the conversation simply never updates.
     *
     * Runs on the WebSocket scope - a `SupervisorJob` on `Dispatchers.IO` that outlives any
     * screen - and never propagates a failure: the connection is usable either way, and a route
     * that could not be restored must not stop the user from chatting. `collectLatest` cancels an
     * in-flight pass when the connection flaps again, so a burst of reconnects costs one pass
     * rather than one per reconnect.
     */
    private fun observeConnectionForReadvertise() {
        readvertiseJob?.cancel()

        readvertiseJob = coroutineScope.launch {
            webSocketRepository.isConnected
                .collectLatest { isAuthenticated ->
                    if (!isAuthenticated) return@collectLatest

                    // Cancelled by collectLatest if the connection changes again first.
                    delay(READVERTISE_DELAY_MS)
                    try {
                        // Runs for as long as this connection holds; collectLatest cancels it
                        readvertiseReceiveDidsUseCase.get().readvertiseUntilCancelled()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // The use case already catches per source and per DID; this is the backstop.
                        // The type only: a throwable passed to Logger skips its sanitiser.
                        Logger.e(TAG, "Could not re-advertise receive DIDs: ${e.javaClass.simpleName}")
                    }
                }
        }
    }

    /**
     * Brings this install's push registration up to date each time the connection becomes usable
     * (`docs/protocols/push.md`, "Registration"): a connection whose session lists `push/1` gets the
     * `push-register` or `push-unregister` the intent owes, and any other gets nothing. An
     * authenticated connection exists only inside a session a PIN opened, so no Firebase server is
     * contacted for it before a PIN.
     *
     * It brings it up to date again each time the user allows notifications while the connection
     * is usable: `message` is registered only while a message wake can show, and the PIN's
     * permission dialog is usually still open when the connection's own pass runs. That pass is
     * not cancelled for it; the registrar sends one push frame at a time, so the second waits for
     * the first.
     *
     * It also brings it up to date once a day for as long as the connection stays up
     * ([AppConstants.Mediator.READVERTISE_INTERVAL_MS]): the mediator keeps a push row for 30 days
     * after its last registration and the registrar renews one that is 7 days old, so a socket that
     * lives for weeks (all chats over Tor keep one) does not let the registration lapse. The
     * registrar acts for the transport the user selected, Google or UnifiedPush, so the same pass
     * renews either; nothing here names a transport.
     *
     * Runs on the WebSocket scope and never propagates a failure. `collectLatest` cancels a pass
     * when the connection flaps again; the registrar records a registration as owed before its
     * frame goes out, so the next connection sends it again.
     */
    private fun observeConnectionForPushRegistration() {
        pushRegistrationJob?.cancel()
        notificationGrantJob?.cancel()

        pushRegistrationJob = coroutineScope.launch {
            webSocketRepository.isConnected
                .collectLatest { isAuthenticated ->
                    if (!isAuthenticated) return@collectLatest

                    // Cancelled by collectLatest if the connection changes again first.
                    delay(PUSH_REGISTRATION_DELAY_MS)
                    syncPushRegistration()
                    // A socket that stays up for days sees no new connection, and the mediator keeps a
                    // push row for 30 days after its last registration: the registrar re-registers a
                    // registration of 7 days or more, so a pass a day keeps it inside that, on the
                    // re-advertise's own clock. It ends with the connection (collectLatest).
                    while (true) {
                        delay(AppConstants.Mediator.READVERTISE_INTERVAL_MS + Random.nextLong(AppConstants.Mediator.READVERTISE_JITTER_MS))
                        syncPushRegistration()
                    }
                }
        }
        notificationGrantJob = coroutineScope.launch {
            notificationPermissionPrompter.grants.collect {
                if (webSocketRepository.isConnected.value) syncPushRegistration()
            }
        }
    }

    private suspend fun syncPushRegistration() {
        try {
            syncPushRegistrationUseCase.get()()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The registrar already catches its own failures; this is the backstop.
            // The type only: a throwable passed to Logger skips its sanitiser.
            Logger.e(TAG, "Could not bring the push registration up to date: ${e.javaClass.simpleName}")
        }
    }

    /**
     * Observes authentication state and connects/disconnects WebSocket accordingly
     * Stores the Job to allow manual cancellation when needed
     */
    private fun observeAuthenticationState() {
        // Cancel any existing observation before starting a new one
        authStateCollectionJob?.cancel()

        authStateCollectionJob = coroutineScope.launch {
            // Combine setup completed and authenticated states
            authStateManager.isSetupCompleted.combine(
                authStateManager.isAuthenticated,
            ) { isSetupCompleted, isAuthenticated ->
                Logger.d(TAG, "Auth state check: setupCompleted=$isSetupCompleted, authenticated=$isAuthenticated")
                isSetupCompleted && isAuthenticated
            }
                .distinctUntilChanged() // Only emit when the value actually changes
                .collect { shouldConnect ->
                    Logger.i(TAG, "WebSocket connection decision: shouldConnect=$shouldConnect")
                    if (shouldConnect) {
                        Logger.i(TAG, "✅ TRIGGERING WEBSOCKET CONNECTION - User authenticated and setup completed")
                        connectWebSocket()
                    } else {
                        Logger.i(TAG, "❌ DISCONNECTING WEBSOCKET - User not authenticated")
                        disconnectWebSocket()
                    }
                }
        }
    }

    /**
     * Cleanup method to cancel auth state observation
     * Should be called when the WebSocket lifecycle ends (e.g., app logout)
     */
    fun cleanup() {
        Logger.d(TAG, "Cleaning up WebSocketInitializer")
        authStateCollectionJob?.cancel()
        authStateCollectionJob = null
        outboxSweepJob?.cancel()
        outboxSweepJob = null
        readvertiseJob?.cancel()
        readvertiseJob = null
        pushRegistrationJob?.cancel()
        pushRegistrationJob = null
        notificationGrantJob?.cancel()
        notificationGrantJob = null
    }

    /**
     * Hands the inbound pipeline the full set of handlers. Every session calls it as it opens, before anything can dial: a frame that
     * finds no handler is left unrecorded and unACKed. Registration is keyed, so a repeat changes nothing.
     */
    fun registerHandlers() {
        Logger.d(TAG, "Registering the incoming message handlers")
        webSocketRepository.addMessageHandler(INVITATION_HANDLER_ID, invitationHandler)
        webSocketRepository.addMessageHandler(CHAT_MESSAGE_HANDLER_ID, chatMessageHandler)
        webSocketRepository.addMessageHandler(GROUP_MESSAGE_HANDLER_ID, groupMessageHandler)
        webSocketRepository.addMessageHandler(WHISTLE_MESSAGE_HANDLER_ID, whistleMessageHandler)
        webSocketRepository.addMessageHandler(DELIVERED_RECEIPT_HANDLER_ID, deliveredReceiptHandler)
        webSocketRepository.addMessageHandler(ATTACHMENT_MESSAGE_HANDLER_ID, attachmentMessageHandler)
        webSocketRepository.addMessageHandler(FETCH_STATUS_HANDLER_ID, fetchStatusHandler)
        webSocketRepository.addMessageHandler(CONTROL_FRAME_HANDLER_ID, controlFrameHandler)
        // The ratchet's own bare message
        webSocketRepository.addMessageHandler(RATCHET_INIT_HANDLER_ID, ratchetInitHandler)
    }

    /** [PrivacyLevelFollower.settle], which must not keep the session from connecting. */
    private suspend fun settleLevel() {
        try {
            privacyLevel.get().settle()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "The level was not settled: ${e.javaClass.simpleName}")
        }
    }

    /**
     * Connect to WebSocket server
     */
    private suspend fun connectWebSocket() {
        try {
            // No isConnected guard here: isConnected now means "authenticated", which is false for
            // the whole window between the socket opening and the mediator ACKing our AUTH.
            // Guarding on it would skip handler registration for a connection that is mid-handshake.
            // WebSocketManager.connect() is itself a no-op when a socket already exists, and
            // handlers are keyed by id so re-registering is idempotent.

            registerHandlers()

            // Frames a previous session took in and did not finish run before the first frame of
            // this connection. A failure leaves the rows PENDING for the next session.
            Logger.d(TAG, "Replaying pending inbound messages")
            webSocketRepository.replayInbox()

            // A level not taken over or not told, before anything dials
            settleLevel()

            // The whistle links follow the session: they take frames into the same pipeline, so
            // they start after the handlers are in place
            whistleLinks.get().onSessionOpen()
            linksOpened = true

            Logger.d(TAG, "Attempting WebSocket connection...")
            connectWebSocketUseCase()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The type only: a throwable passed to Logger skips its sanitiser.
            Logger.e(TAG, "Failed to connect WebSocket: ${e.javaClass.simpleName}")
        }
    }

    /**
     * Disconnect from WebSocket server
     */
    private suspend fun disconnectWebSocket() {
        try {
            // No isConnected guard here either: a socket that is open but not yet authenticated
            // reports isConnected == false, and skipping the disconnect would leave it dangling
            // (still reconnecting in the background) after the user logs out.
            // WebSocketManager.disconnect() is safe to call when there is nothing to close.
            // The whistle links end first: their origins are retired before the handlers go, so a
            // frame still in the pipeline is neither handled nor ACKed, and Tor stops with them
            // A process that never opened a session (the login screen) builds no link at all.
            if (linksOpened) {
                linksOpened = false
                whistleLinks.get().onSessionClosed()
            }

            Logger.d(TAG, "Attempting WebSocket disconnection...")
            disconnectWebSocketUseCase()

            // InboundPipeline.dispatch snapshots the handlers and then checks that disconnect()
            // has not retired the message's connection, so handlers may only be removed after
            // disconnect(). A snapshot that passes that check is then complete.
            Logger.d(TAG, "Removing incoming invitation message handler")
            webSocketRepository.removeMessageHandler(INVITATION_HANDLER_ID)

            Logger.d(TAG, "Removing incoming chat message handler")
            webSocketRepository.removeMessageHandler(CHAT_MESSAGE_HANDLER_ID)

            Logger.d(TAG, "Removing incoming group message handler")
            webSocketRepository.removeMessageHandler(GROUP_MESSAGE_HANDLER_ID)

            Logger.d(TAG, "Removing incoming whistle message handler")
            webSocketRepository.removeMessageHandler(WHISTLE_MESSAGE_HANDLER_ID)

            Logger.d(TAG, "Removing incoming delivered receipt handler")
            webSocketRepository.removeMessageHandler(DELIVERED_RECEIPT_HANDLER_ID)

            Logger.d(TAG, "Removing incoming attachment message handler")
            webSocketRepository.removeMessageHandler(ATTACHMENT_MESSAGE_HANDLER_ID)

            Logger.d(TAG, "Removing incoming fetch-status handler")
            webSocketRepository.removeMessageHandler(FETCH_STATUS_HANDLER_ID)

            Logger.d(TAG, "Removing incoming control frame handler")
            webSocketRepository.removeMessageHandler(CONTROL_FRAME_HANDLER_ID)
            webSocketRepository.removeMessageHandler(RATCHET_INIT_HANDLER_ID)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The type only: a throwable passed to Logger skips its sanitiser.
            Logger.e(TAG, "Failed to disconnect WebSocket: ${e.javaClass.simpleName}")
        }
    }
}

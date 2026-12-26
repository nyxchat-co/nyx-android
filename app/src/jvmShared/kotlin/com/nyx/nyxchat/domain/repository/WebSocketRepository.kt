package com.nyx.nyxchat.domain.repository

import com.nyx.nyxchat.domain.model.RoutedFrame
import com.nyx.nyxchat.domain.version.model.SoftUpdate
import com.nyx.nyxchat.domain.websocket.model.AckResult
import com.nyx.nyxchat.domain.websocket.model.FrameTooLargeException
import com.nyx.nyxchat.domain.websocket.model.MediatorNackedException
import com.nyx.nyxchat.domain.websocket.model.SendUnconfirmedException
import com.nyx.nyxchat.domain.websocket.model.UpdateRequired
import kotlinx.coroutines.flow.StateFlow

/**
 * Repository interface for WebSocket operations
 * Following clean architecture principles
 */
interface WebSocketRepository {
    /**
     * Connection state.
     *
     * True only once the mediator has acknowledged our AUTH message — an open socket whose DID
     * the mediator has not registered yet silently drops everything we send.
     */
    val isConnected: StateFlow<Boolean>

    /**
     * Whether a connection is being attempted: true from the moment a dial passes its pause check
     * (a usable network, the app in the foreground) until the connection is no longer wanted or the
     * dial pauses again, and so true while a dial waits out a backoff or its socket is not yet
     * authenticated. False after a disconnect (a locked session included) and while the dial is
     * paused. What waits for [isConnected] reads it to time the wait from when the attempt began.
     */
    val isDialling: StateFlow<Boolean>

    /**
     * Suspends until [isConnected] is true, for at most [timeoutMs].
     *
     * For send paths that would otherwise fail inside a reconnect window: the socket drops,
     * re-authenticates about half a second later, and a send in between is refused although the
     * connection is about to be usable. Returns at once, without suspending, when the socket is
     * already authenticated.
     *
     * `true` says the socket was authenticated at the moment this returned, not that it still is
     * when the caller writes; a send that follows can still fail and has to handle that as before.
     * A cancelled caller gets the `CancellationException`; only the timeout is reported as `false`.
     *
     * @param timeoutMs the longest wait; zero or less means "check once, do not wait"
     * @return true when the socket is authenticated, false when [timeoutMs] elapsed first
     */
    suspend fun awaitConnected(timeoutMs: Long): Boolean

    /**
     * Whether a frame from [did] goes on a mailbox link, which dials when the frame is written and needs
     * nothing of the main socket. With no [did], whether any mailbox exists.
     */
    suspend fun hasMailboxRoute(did: String?): Boolean

    /**
     * Whether everything the mediator took in for this account before [moment], on this device's clock,
     * has come on the current connection: a later message was handled, or none has arrived for
     * [com.nyx.nyxchat.constants.AppConstants.Invite.DRAIN_SETTLE_MS]. False while not [isConnected].
     */
    fun hasReceivedAllBefore(moment: Long): Boolean

    /**
     * How long the mediator's queue of messages has brought nothing more on the current connection, with everything it did bring
     * handled: from the AUTH on, or from the last message. 0 while not [isConnected].
     */
    fun queueQuietMs(): Long

    /**
     * Connect to WebSocket server
     */
    suspend fun connect()

    /**
     * Disconnect from WebSocket server
     */
    suspend fun disconnect()

    /**
     * Suspends until no inbound message is being handled: at once when none is, and otherwise
     * once every handler has returned for the message in hand.
     *
     * After [disconnect], one return covers every message of the connection it ended: those still
     * queued are dropped, unrecorded, before any handler, and the mediator redelivers them after
     * the next login. Sets no bound of its own; the caller does.
     */
    suspend fun awaitInboundIdle()

    /**
     * Why the mediator refuses this build's forwards, or null when it does not: the `min_client` of
     * the session this connection authenticated with is above the build, or a forward was NACKed
     * `update_required` and none has been taken since. Cleared by a connection whose session asks
     * for no newer build, by the next forward the mediator answers with an ACK or a NACK of another
     * code, and by [disconnect]. The connection probes the mediator itself every few minutes while it
     * is set. The update screens and the read-only composer read it.
     */
    val updateRequired: StateFlow<UpdateRequired?>

    /**
     * The newer build the mediator announced in the session of the last authenticated connection
     * while it still takes this one: [com.nyx.nyxchat.domain.version.model.UpdateLevel.AVAILABLE] or
     * `URGENT`; null when it announced none. Kept while the socket drops and reconnects, and cleared
     * by [disconnect]. The update banner reads it.
     */
    val softUpdate: StateFlow<SoftUpdate?>

    /**
     * Whether this phone's clock looks wrong: the mediator's own frame, its AUTH ACK first, failed
     * the time check, or several frames in a row did on an authenticated connection. Cleared by the
     * next frame that unpacks and by [disconnect]. The clock banner reads it.
     */
    val clockFault: StateFlow<Boolean>

    /**
     * Whether a send may go to the mediator although [updateRequired] is set, as a probe: true when
     * it is not set, and, while it is, for one caller each
     * [com.nyx.nyxchat.constants.AppConstants.Mediator.UPDATE_REQUIRED_PROBE_INTERVAL_MS] after the
     * state was raised or last probed. The mediator's answer to the probe moves [updateRequired]:
     * an ACK clears it, a NACK raises it again.
     */
    fun claimUpdateRequiredProbe(): Boolean

    /**
     * Writes [frame], a peer message packed by [com.nyx.nyxchat.data.navia.NaviaManager.packRouted],
     * on the socket and waits for the mediator's ACK or NACK of [RoutedFrame.ackId], for at most
     * [com.nyx.nyxchat.constants.AppConstants.WebSocket.SEND_CONFIRM_TIMEOUT_MS].
     *
     * Returning means the mediator queued the frame. A frame it NACKed had no effect, so sending it
     * again is safe.
     *
     * @throws MediatorNackedException when the mediator NACKed the frame; the code says why
     * @throws SendUnconfirmedException when the frame was written and the socket dropped while it
     *   waited, or the mediator did not answer in time. The frame may then have reached the
     *   mediator, so a caller must not undo what the peer may already act on, and one that sends it
     *   again must be safe to repeat.
     * @throws IllegalStateException when the socket is not authenticated or refuses the frame:
     *   nothing was written
     * @throws FrameTooLargeException if the frame is over the app's frame budget (docs/protocols/attachments.md, "Limits");
     *   nothing was sent, and the connection stays up for the next frame
     */
    suspend fun sendRouted(frame: RoutedFrame)

    /**
     * Writes [frame] on the socket and does not wait for the mediator's answer, which matches no
     * waiter and is dropped. For the courtesy frames a message handler sends from the ordered
     * inbound path (a `delivered` receipt): waiting there would hold every
     * message behind it for a round trip, and a lost one costs a tick mark, not a message.
     *
     * @throws IllegalStateException when the socket is not authenticated or refuses the frame
     * @throws FrameTooLargeException if the frame is over the app's frame budget
     */
    suspend fun sendRoutedUnconfirmed(frame: RoutedFrame)

    /**
     * Writes [frame] and waits up to [timeoutMs] for the mediator's answer to its
     * [RoutedFrame.ackId]. The result says what the mediator did: [AckResult.Acked] when it queued
     * the frame, [AckResult.Nacked] when it refused it. Any other result leaves the outcome
     * unknown, so a caller that retries must be safe to repeat.
     */
    suspend fun sendRoutedAndConfirm(frame: RoutedFrame, timeoutMs: Long): AckResult

    /**
     * Register a handler for incoming messages with a unique identifier.
     *
     * Incoming messages are applied in the order they arrived on the socket: handlers run one at
     * a time, and the next message waits until every handler has returned for the current one.
     * A handler therefore awaits its own work (so a whistle accept has rebound its participant
     * before the receipt that follows it is looked up) and keeps every wait bounded. Awaiting a
     * mediator ACK is safe; ACK frames are resolved ahead of the handlers.
     *
     * @param id Unique identifier for this handler (used for removal)
     * @param handler Function to handle incoming messages
     */
    fun addMessageHandler(id: String, handler: suspend (String) -> Unit)

    /**
     * Remove a message handler by its identifier
     * @param id The unique identifier of the handler to remove
     */
    fun removeMessageHandler(id: String)

    /**
     * Runs the registered handlers over every inbound frame a previous session took in and did
     * not finish (the PENDING rows of the inbound journal), oldest first, and returns once they
     * have. Called after the handlers are registered and before the socket connects, so those
     * frames are handled before the first frame of the new connection. Every handler is
     * idempotent, because a frame whose first run died part way runs them all again.
     */
    suspend fun replayInbox()
}

/**
 * Whether a frame from [did] can be written now: on the main socket when it is authenticated, or on the
 * mailbox's own link when [did] is a mailbox DID. With no [did], whether any route is up or dialable.
 */
suspend fun WebSocketRepository.canSendFrom(did: String?): Boolean = isConnected.value || hasMailboxRoute(did)

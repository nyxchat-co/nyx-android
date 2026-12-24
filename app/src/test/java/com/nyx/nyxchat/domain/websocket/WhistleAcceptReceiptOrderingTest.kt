package com.nyx.nyxchat.domain.websocket

import com.nyx.nyxchat.data.local.database.dao.InboxAdmission
import com.nyx.nyxchat.data.local.database.dao.InboxJournalDao
import com.nyx.nyxchat.data.local.database.entity.InboxJournalEntity
import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.repository.WebSocketRepositoryImpl
import com.nyx.nyxchat.data.websocket.AckTracker
import com.nyx.nyxchat.data.websocket.WebSocketManager
import com.nyx.nyxchat.data.websocket.control.ControlCorrelator
import com.nyx.nyxchat.data.whistle.MailboxLinks
import com.nyx.nyxchat.domain.attachment.handler.IncomingAttachmentMessageHandler
import com.nyx.nyxchat.domain.attachment.handler.IncomingFetchStatusHandler
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.auth.NoEngagedCallHook
import com.nyx.nyxchat.domain.chat.handler.IncomingChatMessageHandler
import com.nyx.nyxchat.domain.control.handler.IncomingControlFrameHandler
import com.nyx.nyxchat.domain.control.usecase.FlushControlOutboxUseCase
import com.nyx.nyxchat.domain.group.handler.IncomingGroupMessageHandler
import com.nyx.nyxchat.domain.group.usecase.RetryPendingGroupFramesUseCase
import com.nyx.nyxchat.domain.invite.handler.IncomingInvitationHandler
import com.nyx.nyxchat.domain.invite.usecase.ResumeUnconfirmedInviteAcceptsUseCase
import com.nyx.nyxchat.domain.message.DeferredReceipts
import com.nyx.nyxchat.domain.message.handler.IncomingDeliveredReceiptHandler
import com.nyx.nyxchat.domain.message.usecase.RetryFailedMessagesUseCase
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.notification.IncomingNotifier
import com.nyx.nyxchat.domain.push.usecase.SyncPushRegistrationUseCase
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.MediatorDidRepository
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.domain.websocket.usecase.ConnectWebSocketUseCase
import com.nyx.nyxchat.domain.websocket.usecase.DisconnectWebSocketUseCase
import com.nyx.nyxchat.domain.websocket.usecase.ReadvertiseReceiveDidsUseCase
import com.nyx.nyxchat.domain.whistle.WhistleSession
import com.nyx.nyxchat.domain.whistle.handler.IncomingWhistleMessageHandler
import com.nyx.nyxchat.domain.whistle.model.WhistleCloseReason
import com.nyx.nyxchat.domain.whistle.model.WhistleInboundResult
import com.nyx.nyxchat.domain.whistle.repository.WhistleRepository
import com.nyx.nyxchat.ui.notification.NotificationPermissionRequester
import com.nyx.nyxchat.unpackedOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Replays the live whistle race end to end through the real inbound path: [WebSocketManager],
 * [WebSocketRepositoryImpl], [WebSocketInitializer], [IncomingWhistleMessageHandler] and
 * [IncomingDeliveredReceiptHandler].
 *
 * The gateway sends `navia-whistle/2.0/accept` from the opener DID, naming the thread DID, and then, from that thread DID, the `delivered`
 * receipt for the open text (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet"). The receipt resolves its conversation
 * only once the accept has rebound the organisation participant to the thread DID. In an E2E run
 * the receipt was looked up about 26 ms before that rebind, matched nothing and was
 * dropped, so the open text stayed on a single tick. With frames applied in arrival order the
 * receipt always sees the rebound participant.
 *
 * An E2E run showed the reverse order too: the mediator re-delivered through a stale
 * half-open socket of the same user, and the receipt arrived minutes before the accept. The
 * receipt handler then holds the ids in [DeferredReceipts], and the whistle handler replays them
 * once the accept has rebound the participant. Both handlers share one holder here, as they share
 * the Hilt singleton in the app.
 *
 * The whistle repository is a fake whose accept waits (in virtual time) before rebinding, and the
 * message repository is a mock backed by the same in-memory state, applying the production rule
 * that a `PENDING` whistle resolves to no conversation.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class WhistleAcceptReceiptOrderingTest {

    private companion object {
        const val TYPE_WHISTLE_ACCEPT = "https://didcomm.org/navia-whistle/2.0/accept"
        const val TYPE_DELIVERED = "https://didcomm.org/navia/1.0/delivered"

        const val WHISTLE_DID = "did:peer:2.EzSourceWhistleDid"
        const val OPENER_DID = "did:peer:2.EzOrganisationOpenerDid"
        const val THREAD_DID = "did:peer:2.EzOrganisationThreadDid"

        const val CONVERSATION_ID = "conversation-whistle"
        const val OPEN_TEXT_ID = "open-text-1"

        const val ACCEPT_PAYLOAD = "accept-jwe"
        const val DELIVERED_PAYLOAD = "delivered-jwe"
        const val ACCEPT_FRAME = "{\"delivery_id\":\"delivery-accept\",\"json\":\"$ACCEPT_PAYLOAD\"}"
        const val DELIVERED_FRAME = "{\"delivery_id\":\"delivery-receipt\",\"json\":\"$DELIVERED_PAYLOAD\"}"

        /** The gap logcat showed between the receipt lookup and the rebind. */
        const val OBSERVED_REBIND_DELAY_MS = 26L
    }

    // in-memory state

    private var conversation = Conversation(
        id = CONVERSATION_ID,
        name = "Nyx Demo Desk",
        participants = listOf(
            Participant(
                userId = WHISTLE_DID,
                displayName = "Me",
                avatarUrl = null,
                role = ParticipantRole.MEMBER,
                joinedAt = 0L,
                isCurrentUser = true,
            ),
            Participant(
                userId = OPENER_DID,
                displayName = "Nyx Demo Desk",
                avatarUrl = null,
                role = ParticipantRole.OWNER,
                joinedAt = 0L,
                isCurrentUser = false,
            ),
        ),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 0L,
        updatedAt = 0L,
        type = ConversationType.WHISTLE,
        status = ConversationStatus.PENDING,
        avatarUrl = null,
        orgId = "org_demo_desk",
    )

    private val messages = mutableMapOf(
        OPEN_TEXT_ID to Message(
            id = OPEN_TEXT_ID,
            conversationId = CONVERSATION_ID,
            senderId = WHISTLE_DID,
            content = "Hello, I have a tip",
            timestamp = 0L,
            status = MessageStatus.SENT,
            type = MessageType.TEXT,
        ),
    )

    /** Rebinds the organisation participant after [acceptDelayMs], as the real repository does. */
    private inner class FakeWhistleRepository(private val acceptDelayMs: Long) : WhistleRepository {
        override suspend fun openWhistle(
            orgId: String,
            expectedDid: String,
            firstMessage: String,
        ): Result<String> = throw UnsupportedOperationException()

        override suspend fun closeWhistle(conversationId: String, reason: WhistleCloseReason): Result<Unit> = throw UnsupportedOperationException()

        override suspend fun eraseAtOrganisation(conversationId: String): Result<Unit> = throw UnsupportedOperationException()

        override suspend fun handleWhistleAccept(messageJson: String): WhistleInboundResult {
            delay(acceptDelayMs)
            val threadDid = JSONObject(messageJson).getJSONObject("body").getString("thread_did")
            conversation = conversation.copy(
                participants = conversation.participants.map { participant ->
                    if (participant.isCurrentUser) participant else participant.copy(userId = threadDid)
                },
                status = ConversationStatus.ACTIVE,
            )
            return WhistleInboundResult.Applied(isMuted = conversation.isMuted, isHidden = conversation.isHidden)
        }

        override suspend fun handleWhistleClose(messageJson: String) = WhistleInboundResult.Unchanged

        override suspend fun handleWhistleRebind(messageJson: String) = WhistleInboundResult.Unchanged

        override suspend fun handleWhistleBusy(messageJson: String) = WhistleInboundResult.Unchanged

        override suspend fun linkedWhistles(): List<com.nyx.nyxchat.domain.whistle.model.LinkedWhistle> = emptyList()

        override suspend fun onLinkUp(whistleDid: String) = Unit

        override fun busyRetryAt(conversationId: String): kotlinx.coroutines.flow.Flow<Long?> = kotlinx.coroutines.flow.flowOf(null)

        override suspend fun isOpenUnconfirmed(conversationId: String): Boolean = false

        override suspend fun resendOpen(conversationId: String): com.nyx.nyxchat.domain.whistle.model.WhistleOpenResend = throw UnsupportedOperationException()
    }

    // collaborators

    private val naviaManager: NaviaManager = mock()
    private val inboxJournalDao: InboxJournalDao = mock()
    private val mediatorDidRepository: MediatorDidRepository = mock()
    private val messageRepository: MessageRepository = mock()
    private val groupRepository: GroupRepository = mock()
    private val authStateManager: AuthenticationStateManager = mock()
    private val connectWebSocketUseCase: ConnectWebSocketUseCase = mock()
    private val incomingGroupMessageHandler: IncomingGroupMessageHandler = mock()

    private val deferredReceipts = DeferredReceipts()

    private val scopes = mutableListOf<CoroutineScope>()

    @After
    fun tearDown() {
        scopes.forEach { it.cancel() }
    }

    private suspend fun stubCollaborators() {
        // Both frames unpack as Navia 2.0.0 hands them over: with a proven sender.
        whenever(naviaManager.isWhistleDidIfOpen(any())).thenReturn(false)
        whenever(naviaManager.isMailboxDidIfOpen(any())).thenReturn(false)
        whenever(naviaManager.unpackIfOpen(any())).thenAnswer { invocation ->
            when (invocation.getArgument<String>(0)) {
                ACCEPT_PAYLOAD -> unpackedOf(
                    id = "accept-1",
                    msgType = TYPE_WHISTLE_ACCEPT,
                    body = "{\"org_id\":\"org_demo_desk\",\"nonce\":\"nonce-1\",\"thread_id\":\"wh_1\",\"thread_did\":\"$THREAD_DID\"}",
                    from = "did:peer:2.EzOpenerDid",
                    to = listOf(WHISTLE_DID),
                )
                DELIVERED_PAYLOAD -> unpackedOf(
                    id = "delivered-1",
                    msgType = TYPE_DELIVERED,
                    body = "{\"ids\":[\"$OPEN_TEXT_ID\"]}",
                    from = THREAD_DID,
                    to = listOf(WHISTLE_DID),
                )
                else -> throw IllegalStateException("unexpected payload")
            }
        }
        whenever(inboxJournalDao.admit(any())).thenAnswer { invocation ->
            InboxAdmission(invocation.getArgument<InboxJournalEntity>(0), isNew = true)
        }
        whenever(inboxJournalDao.markDone(any())).thenReturn(1)
        whenever(mediatorDidRepository.getOwnMediatorDid()).thenReturn("did:peer:2.EzServerFacingDid")
        whenever(naviaManager.packDirectIfOpen(any(), any(), any())).thenReturn("packed-ack")

        // Production rule: a PENDING whistle resolves to nothing, and only a participant's DID
        // resolves the conversation.
        whenever(messageRepository.findConversationByParticipantDid(any())).thenAnswer { invocation ->
            val did = invocation.getArgument<String>(0)
            conversation.takeIf { current ->
                current.status != ConversationStatus.PENDING &&
                    current.participants.any { !it.isCurrentUser && it.userId == did }
            }
        }
        whenever(messageRepository.findMessage(any(), any())).thenAnswer { invocation ->
            messages[invocation.getArgument<String>(1)]?.takeIf { it.senderId == invocation.getArgument<String>(0) }
        }
        whenever(messageRepository.markDelivered(any())).thenAnswer { invocation ->
            val id = invocation.getArgument<String>(0)
            messages[id] = messages.getValue(id).copy(status = MessageStatus.DELIVERED)
            true
        }

        whenever(authStateManager.isSetupCompleted).thenReturn(MutableStateFlow(true))
        whenever(authStateManager.isAuthenticated).thenReturn(MutableStateFlow(true))
        whenever(authStateManager.chatsReopened).thenReturn(MutableSharedFlow())
        whenever(connectWebSocketUseCase.invoke()).thenReturn(Result.Success(Unit))
        whenever(incomingGroupMessageHandler.handleMessage(any())).thenReturn(false)
    }

    /** Wires the real inbound path and returns the manager frames are fed into. */
    private suspend fun TestScope.wire(acceptDelayMs: Long): WebSocketManager {
        stubCollaborators()
        // A child of the background scope, which runTest cancels before it drains the scheduler: the daily push pass never ends on its own
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob(backgroundScope.coroutineContext[Job]))
        scopes += scope

        val webSocketManager = WebSocketManager(
            okHttpClient = mock<OkHttpClient>(),
            userPreferences = mock<UserPreferences>(),
            naviaManager = naviaManager,
            mediatorDidRepository = mediatorDidRepository,
            inboxJournalDao = dagger.Lazy { inboxJournalDao },
            ackTracker = AckTracker(),
            controlCorrelator = ControlCorrelator(),
            lockDeadlineCheck = { false },
            engagedCallHook = NoEngagedCallHook(),
            keyGate = com.nyx.nyxchat.openKeyGate(),
            isInForeground = { true },
            coroutineScope = scope,
        )
        val webSocketRepository = WebSocketRepositoryImpl(webSocketManager = webSocketManager, mailboxLinks = dagger.Lazy { mock<MailboxLinks>() })
        val deliveredReceiptHandler = IncomingDeliveredReceiptHandler(
            messageRepository = messageRepository,
            groupRepository = groupRepository,
            deferredReceipts = deferredReceipts,
        )
        val whistleMessageHandler = IncomingWhistleMessageHandler(
            whistleRepository = FakeWhistleRepository(acceptDelayMs),
            deliveredReceiptHandler = deliveredReceiptHandler,
            incomingNotifier = mock<IncomingNotifier>(),
            didRebind = mock(),
        )
        WebSocketInitializer(
            authStateManager = authStateManager,
            connectWebSocketUseCase = connectWebSocketUseCase,
            disconnectWebSocketUseCase = mock<DisconnectWebSocketUseCase>(),
            webSocketRepository = webSocketRepository,
            incomingInvitationHandler = dagger.Lazy { mock<IncomingInvitationHandler>() },
            incomingChatMessageHandler = dagger.Lazy { mock<IncomingChatMessageHandler>() },
            incomingGroupMessageHandler = dagger.Lazy { incomingGroupMessageHandler },
            incomingWhistleMessageHandler = dagger.Lazy { whistleMessageHandler },
            incomingDeliveredReceiptHandler = dagger.Lazy { deliveredReceiptHandler },
            incomingAttachmentMessageHandler = dagger.Lazy { mock<IncomingAttachmentMessageHandler>() },
            incomingFetchStatusHandler = dagger.Lazy { mock<IncomingFetchStatusHandler>() },
            incomingControlFrameHandler = dagger.Lazy { mock<IncomingControlFrameHandler>() },
            retryFailedMessagesUseCase = dagger.Lazy { mock<RetryFailedMessagesUseCase>() },
            retryPendingGroupFramesUseCase = dagger.Lazy { mock<RetryPendingGroupFramesUseCase>() },
            flushControlOutboxUseCase = dagger.Lazy { mock<FlushControlOutboxUseCase>() },
            resumeUnconfirmedInviteAcceptsUseCase = dagger.Lazy { mock<ResumeUnconfirmedInviteAcceptsUseCase>() },
            whistleLinks = dagger.Lazy { mock<WhistleSession>() },
            readvertiseReceiveDidsUseCase = dagger.Lazy { mock<ReadvertiseReceiveDidsUseCase>() },
            ratchetSessions = dagger.Lazy { mock<com.nyx.nyxchat.domain.ratchet.RatchetSessions>() },
            syncPushRegistrationUseCase = dagger.Lazy { mock<SyncPushRegistrationUseCase>() },
            paySession = dagger.Lazy { com.nyx.nyxchat.domain.pay.PaySession { } },
            freeMonth = dagger.Lazy { com.nyx.nyxchat.domain.pay.FreeMonth.None },
            notificationPermissionPrompter = NotificationPermissionRequester(),
            coroutineScope = scope,
        )

        // Let the initializer see the authenticated state and register its handlers
        advanceUntilIdle()
        return webSocketManager
    }

    // tests

    @Test
    fun `accept followed immediately by delivered moves the open text SENT to DELIVERED`() = runTest {
        // Given
        val manager = wire(acceptDelayMs = OBSERVED_REBIND_DELAY_MS)

        // When - the gateway's two frames arrive back to back
        manager.onInboundFrame(ACCEPT_FRAME)
        manager.onInboundFrame(DELIVERED_FRAME)
        advanceUntilIdle()

        // Then
        assertEquals(ConversationStatus.ACTIVE, conversation.status)
        assertEquals(MessageStatus.DELIVERED, messages.getValue(OPEN_TEXT_ID).status)
    }

    @Test
    fun `a slow accept still lands before the receipt that follows it`() = runTest {
        // Given - a device far slower than the one in the E2E run
        val manager = wire(acceptDelayMs = 5_000L)

        // When
        manager.onInboundFrame(ACCEPT_FRAME)
        manager.onInboundFrame(DELIVERED_FRAME)
        advanceUntilIdle()

        // Then
        assertEquals(MessageStatus.DELIVERED, messages.getValue(OPEN_TEXT_ID).status)
    }

    @Test
    fun `a delivered receipt that arrives before the accept moves the open text SENT to DELIVERED once the accept lands`() = runTest {
        // Given - redelivery through a stale socket hands the receipt over first
        val manager = wire(acceptDelayMs = OBSERVED_REBIND_DELAY_MS)

        // When - the receipt is applied while the whistle is still PENDING
        manager.onInboundFrame(DELIVERED_FRAME)
        advanceUntilIdle()

        // Then - it moves nothing yet and waits in memory
        assertEquals(MessageStatus.SENT, messages.getValue(OPEN_TEXT_ID).status)
        assertEquals(1, deferredReceipts.size)

        // When - the accept lands afterwards
        manager.onInboundFrame(ACCEPT_FRAME)
        advanceUntilIdle()

        // Then - the rebind resolves the thread DID and the held receipt applies
        assertEquals(ConversationStatus.ACTIVE, conversation.status)
        assertEquals(MessageStatus.DELIVERED, messages.getValue(OPEN_TEXT_ID).status)
        assertEquals(0, deferredReceipts.size)
    }

    @Test
    fun `a delivered receipt with no accept leaves the open text SENT`() = runTest {
        // Given - the whistle is still PENDING, so the thread DID belongs to no conversation
        val manager = wire(acceptDelayMs = OBSERVED_REBIND_DELAY_MS)

        // When
        manager.onInboundFrame(DELIVERED_FRAME)
        advanceUntilIdle()

        // Then - the authorisation rule is unchanged: the receipt moves nothing and only waits in
        // memory for an accept that binds its DID
        assertEquals(ConversationStatus.PENDING, conversation.status)
        assertEquals(MessageStatus.SENT, messages.getValue(OPEN_TEXT_ID).status)
        assertEquals(1, deferredReceipts.size)
    }
}

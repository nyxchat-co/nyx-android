package com.nyx.nyxchat.domain.websocket

import androidx.room.Room
import com.nyx.nyxchat.data.attachments.transfer.NoOutgoingAttachments
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.receipts.testReceiptBatcher
import com.nyx.nyxchat.data.repository.ContactRepositoryImpl
import com.nyx.nyxchat.data.repository.ContactVerificationRepositoryImpl
import com.nyx.nyxchat.data.repository.MessageRepositoryImpl
import com.nyx.nyxchat.data.repository.WebSocketRepositoryImpl
import com.nyx.nyxchat.data.websocket.AckTracker
import com.nyx.nyxchat.data.websocket.WebSocketManager
import com.nyx.nyxchat.data.websocket.control.ControlCorrelator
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
import com.nyx.nyxchat.domain.invite.handler.InvitationPrompter
import com.nyx.nyxchat.domain.invite.usecase.ProcessIncomingInvitationUseCase
import com.nyx.nyxchat.domain.invite.usecase.ProcessInviteAcceptUseCase
import com.nyx.nyxchat.domain.invite.usecase.ResumeUnconfirmedInviteAcceptsUseCase
import com.nyx.nyxchat.domain.message.handler.IncomingDeliveredReceiptHandler
import com.nyx.nyxchat.domain.message.usecase.RetryFailedMessagesUseCase
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.notification.IncomingNotifier
import com.nyx.nyxchat.domain.push.usecase.SyncPushRegistrationUseCase
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.MediatorDidRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.websocket.usecase.ConnectWebSocketUseCase
import com.nyx.nyxchat.domain.websocket.usecase.DisconnectWebSocketUseCase
import com.nyx.nyxchat.domain.websocket.usecase.ReadvertiseReceiveDidsUseCase
import com.nyx.nyxchat.domain.whistle.WhistleSession
import com.nyx.nyxchat.domain.whistle.handler.IncomingWhistleMessageHandler
import com.nyx.nyxchat.routed
import com.nyx.nyxchat.ui.notification.NotificationPermissionRequester
import com.nyx.nyxchat.unpackedOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import uniffi.navia_core.UnpackedMessage
import java.util.concurrent.Executor

/**
 * The same QR code scanned twice, replayed through the real inbound path ([WebSocketManager],
 * [WebSocketRepositoryImpl], [WebSocketInitializer], [IncomingInvitationHandler] with the real
 * [ProcessInviteAcceptUseCase], and [IncomingChatMessageHandler]) against a real in-memory
 * database behind the real [MessageRepositoryImpl] and [ContactRepositoryImpl].
 *
 * Each scan leaves a PENDING DIRECT row for the same peer, each with its own pairwise DID of ours,
 * and the inviter accepts one INVITE only. The accept is bound to its row by `to`, activates it,
 * and folds the other rows into it. A chat message is filed by its `from` alone, so which row it
 * lands in depends on whether the accept was applied first:
 *
 *  - accept, then message (the order the inviter sends them): the handler applies the accept
 *    before the pipeline dispatches the next frame, so the message finds the leftover row gone
 *    and lands straight in the row that went live, and its `delivered` receipt goes out from the
 *    DID the inviter paired with.
 *  - message, then accept (redelivery through a stale socket can hand them over in that order):
 *    the message lands in a PENDING row, and the accept's fold moves it into the row that went
 *    live, with its unread count. Its receipt already went out from the row it first landed in,
 *    which is the known limitation documented on [ProcessInviteAcceptUseCase].
 *
 * Room runs on a direct executor, so every query finishes before the coroutine that issued it
 * resumes and virtual time covers the whole pipeline. Each DAO write is its own statement, as in
 * [com.nyx.nyxchat.data.repository.MessageRepositoryImplReceiptRaceTest]: these cases are about
 * order, and the atomicity of the fold belongs to Room.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class InviteAcceptMessageOrderingTest {

    private companion object {
        const val TYPE_INVITE_ACCEPT = "https://didcomm.org/navia/1.0/invite-accept"
        const val TYPE_CHAT_MESSAGE = "https://example.org/protocols/basic/1.0/message"

        /** The inviter's DID from the QR code: the `from` of its accept and of its messages. */
        const val PEER_DID = "did:peer:2.Ez6LSpeerFromTheQrCode0000000000000000000000000000"
        const val FIRST_SCAN_DID = "did:peer:2.Ez6LSfirstScanPairwiseDid000000000000000000000000"
        const val SECOND_SCAN_DID = "did:peer:2.Ez6LSsecondScanPairwiseDid00000000000000000000000"

        const val FIRST_SCAN_ID = "conversation-first-scan"
        const val SECOND_SCAN_ID = "conversation-second-scan"

        const val MESSAGE_ID = "5b0f1d0e-8f7c-4a52-9d5e-1c2b3a4d5e6f"
        const val MESSAGE_PAYLOAD = "message-jwe"
        const val MESSAGE_FRAME = "{\"delivery_id\":\"delivery-message\",\"json\":\"$MESSAGE_PAYLOAD\"}"

        /** A device far slower than any in the field, so no scheduling detail decides the order. */
        const val SLOW_ACCEPT_MS = 5_000L
    }

    private lateinit var database: TestAppDatabase

    // collaborators

    private val pipelineNavia: NaviaManager = mock()
    private val repositoryNavia: NaviaManager = mock()
    private val outboundSocket: WebSocketRepository = mock()
    private val mediatorDidRepository: MediatorDidRepository = mock()
    private val groupRepository: GroupRepository = mock()
    private val authStateManager: AuthenticationStateManager = mock()
    private val connectWebSocketUseCase: ConnectWebSocketUseCase = mock()
    private val incomingGroupMessageHandler: IncomingGroupMessageHandler = mock()
    private val processIncomingInvitationUseCase: ProcessIncomingInvitationUseCase = mock()

    /** Payloads the pipeline can unpack, by the payload string in the frame. */
    private val unpackable = mutableMapOf<String, UnpackedMessage>()

    /** Our DID on every `delivered` receipt the repository packed, in order. */
    private val receiptSenders = mutableListOf<String>()

    /** The real queue: a receipt leaves behind a frame of the user, which [releaseReceipt] stands in for. */
    private lateinit var receiptQueue: com.nyx.nyxchat.data.receipts.DeliveredReceiptBatcher

    private suspend fun releaseReceipt(conversationId: String) = receiptQueue.release(conversationId, PEER_DID)

    private val scopes = mutableListOf<CoroutineScope>()

    @Before
    fun setup() {
        val direct = Executor { it.run() }
        database = Room.inMemoryDatabaseBuilder(
            org.robolectric.RuntimeEnvironment.getApplication(),
            TestAppDatabase::class.java,
        ).allowMainThreadQueries()
            .setQueryExecutor(direct)
            .setTransactionExecutor(direct)
            .build()
    }

    @After
    fun tearDown() {
        scopes.forEach { it.cancel() }
        database.close()
    }

    // tests

    @Test
    fun `a message right behind the accept lands in the row that went live`() = runTest {
        // Given the QR code scanned twice, and the inviter accepted the INVITE of the second scan
        val manager = wire()
        givenPendingRow(FIRST_SCAN_ID, selfDid = FIRST_SCAN_DID)
        givenPendingRow(SECOND_SCAN_ID, selfDid = SECOND_SCAN_DID)

        // When the inviter's accept and its first message arrive back to back
        manager.onInboundFrame(acceptFrame(to = SECOND_SCAN_DID))
        manager.onInboundFrame(MESSAGE_FRAME)
        advanceUntilIdle()

        // Then
        releaseReceipt(SECOND_SCAN_ID)
        assertMessageInLiveRow()
        // and the receipt comes from the DID the inviter paired with, so it can apply it
        assertEquals(listOf(SECOND_SCAN_DID), receiptSenders)
    }

    @Test
    fun `a slow accept still lands before the message that follows it`() = runTest {
        // Given
        val manager = wire(acceptDelayMs = SLOW_ACCEPT_MS)
        givenPendingRow(FIRST_SCAN_ID, selfDid = FIRST_SCAN_DID)
        givenPendingRow(SECOND_SCAN_ID, selfDid = SECOND_SCAN_DID)

        // When
        manager.onInboundFrame(acceptFrame(to = SECOND_SCAN_DID))
        manager.onInboundFrame(MESSAGE_FRAME)
        advanceUntilIdle()

        // Then the message was never filed in the leftover row: its receipt would have left from
        // the first scan's DID, which the inviter never paired with
        releaseReceipt(SECOND_SCAN_ID)
        assertMessageInLiveRow()
        assertEquals(listOf(SECOND_SCAN_DID), receiptSenders)
    }

    @Test
    fun `a message that arrives before its accept is moved into the row that went live`() = runTest {
        // Given
        val manager = wire()
        givenPendingRow(FIRST_SCAN_ID, selfDid = FIRST_SCAN_DID)
        givenPendingRow(SECOND_SCAN_ID, selfDid = SECOND_SCAN_DID)

        // When the message is handed over first
        manager.onInboundFrame(MESSAGE_FRAME)
        advanceUntilIdle()

        // Then it is filed by its `from` alone, in the first PENDING row the lookup lists
        assertEquals(FIRST_SCAN_ID, database.messageDao().findBySenderAndWireId(PEER_DID, MESSAGE_ID)?.conversationId)
        releaseReceipt(FIRST_SCAN_ID)
        // and its receipt leaves from that row's DID: the known limitation, not recovered below
        assertEquals(listOf(FIRST_SCAN_DID), receiptSenders)

        // When the accept for the second scan lands afterwards
        manager.onInboundFrame(acceptFrame(to = SECOND_SCAN_DID))
        advanceUntilIdle()

        // Then the message moved with its unread count, and the leftover row is gone
        assertMessageInLiveRow()
        assertEquals(listOf(FIRST_SCAN_DID), receiptSenders)
    }

    @Test
    fun `two PENDING rows with the same DID of ours end as one ACTIVE row`() = runTest {
        // Given a retried invite: the INVITE failed to send, the rollback delete failed too, and
        // the retry wrote a second row with the same pairwise DID
        val manager = wire()
        givenPendingRow(FIRST_SCAN_ID, selfDid = FIRST_SCAN_DID)
        givenPendingRow(SECOND_SCAN_ID, selfDid = FIRST_SCAN_DID)

        // When the accept for that DID arrives
        manager.onInboundFrame(acceptFrame(to = FIRST_SCAN_DID))
        advanceUntilIdle()

        // Then one row went ACTIVE and the other was folded into it
        val rows = database.conversationDao().getConversationsByType(ConversationType.DIRECT.name)
        assertEquals(1, rows.size)
        val live = rows.single()
        assertTrue("Expected one of the two rows, got ${live.id}", live.id in setOf(FIRST_SCAN_ID, SECOND_SCAN_ID))
        assertEquals(ConversationStatus.ACTIVE.name, live.status)
        // and the contact is filed under the row that survived
        assertEquals(PEER_DID, database.contactDao().getContactById(live.id)?.did)
    }

    @Test
    fun `a word code row with no name for the owner takes the name from the accept`() = runTest {
        // Given the row an entered word code makes: the code names no one, so the peer is blank
        val manager = wire()
        givenPendingRow(FIRST_SCAN_ID, selfDid = FIRST_SCAN_DID, peerName = "")

        // When the owner's accept arrives with its name
        manager.onInboundFrame(acceptFrame(to = FIRST_SCAN_DID))
        advanceUntilIdle()

        // Then the chat and the contact both hold that name
        val row = database.conversationDao().getConversationById(FIRST_SCAN_ID)!!
        val peer = ConversationMapper.toDomainModel(row).participants.single { !it.isCurrentUser }
        assertEquals("Bojana", peer.displayName)
        assertEquals("Bojana", database.contactDao().getContactById(FIRST_SCAN_ID)?.displayName)
    }

    // assertions

    /** The message sits in the second scan's row, now ACTIVE and unread once; the first is gone. */
    private suspend fun assertMessageInLiveRow() {
        val conversationDao = database.conversationDao()
        assertEquals(SECOND_SCAN_ID, database.messageDao().findBySenderAndWireId(PEER_DID, MESSAGE_ID)?.conversationId)
        val live = conversationDao.getConversationById(SECOND_SCAN_ID)
        assertEquals(ConversationStatus.ACTIVE.name, live?.status)
        assertEquals(1, live?.unreadCount)
        assertNull(conversationDao.getConversationById(FIRST_SCAN_ID))
        assertEquals(PEER_DID, database.contactDao().getContactById(SECOND_SCAN_ID)?.did)
        assertNull(database.contactDao().getContactById(FIRST_SCAN_ID))
    }

    // wiring

    private suspend fun stubCollaborators() {
        unpackable[MESSAGE_PAYLOAD] = unpackedOf(
            id = MESSAGE_ID,
            msgType = TYPE_CHAT_MESSAGE,
            body = "zdravo",
            from = PEER_DID,
            to = listOf(SECOND_SCAN_DID),
        )
        whenever(pipelineNavia.isWhistleDidIfOpen(any())).thenReturn(false)
        whenever(pipelineNavia.isMailboxDidIfOpen(any())).thenReturn(false)
        whenever(pipelineNavia.unpackIfOpen(any())).thenAnswer { invocation ->
            unpackable[invocation.getArgument<String>(0)] ?: throw IllegalStateException("unexpected payload")
        }
        whenever(pipelineNavia.packDirectIfOpen(any(), any(), any())).thenReturn("packed-ack")
        whenever(mediatorDidRepository.getOwnMediatorDid()).thenReturn("did:peer:2.EzServerFacingDid")

        whenever(outboundSocket.isConnected).thenReturn(MutableStateFlow(true))
        whenever(repositoryNavia.packRoutedIfOpen(any(), any(), any())).thenAnswer { invocation ->
            val envelope = JSONObject(invocation.getArgument<String>(0))
            if (envelope.optString("type").endsWith("/delivered")) receiptSenders += invocation.getArgument<String>(1)
            routed("packed-receipt")
        }

        // Not an INVITE: every frame that is not an accept is offered to the INVITE path as well
        whenever(processIncomingInvitationUseCase(any())).thenReturn(ProcessIncomingInvitationUseCase.Result.Error("not an invite"))
        whenever(incomingGroupMessageHandler.handleMessage(any())).thenReturn(false)
        whenever(authStateManager.isSetupCompleted).thenReturn(MutableStateFlow(true))
        whenever(authStateManager.isAuthenticated).thenReturn(MutableStateFlow(true))
        whenever(connectWebSocketUseCase.invoke()).thenReturn(Result.Success(Unit))
    }

    /**
     * Wires the real inbound path over the in-memory database and returns the manager frames are
     * fed into. [acceptDelayMs] holds the accept's compare-and-set that long, in virtual time.
     */
    private suspend fun TestScope.wire(acceptDelayMs: Long = 0L): WebSocketManager {
        stubCollaborators()
        // A child of the background scope, which runTest cancels before it drains the scheduler: the daily push pass never ends on its own
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob(backgroundScope.coroutineContext[Job]))
        scopes += scope

        val conversationDao = slowAccept(database.conversationDao(), acceptDelayMs)
        val messageRepository = MessageRepositoryImpl(
            messageDao = database.messageDao(),
            conversationDao = conversationDao,
            groupMemberDao = database.groupMemberDao(),
            groupInviteDao = mock(),
            groupRosterOutboxDao = database.groupRosterOutboxDao(),
            contactDao = database.contactDao(),
            naviaManager = repositoryNavia,
            webSocketRepository = outboundSocket,
            groupRepository = groupRepository,
            transaction = object : DatabaseTransactionRunner {
                override suspend fun <R> invoke(block: suspend () -> R): R = block()
            },
            mediatorAuthAdvertiser = mock(),
            chatDeleteOutboxDao = org.mockito.kotlin.mock(),
            outgoingAttachments = NoOutgoingAttachments,
            whistleWire = com.nyx.nyxchat.data.whistle.NoWhistleWire,
        )
        val acceptUseCase = ProcessInviteAcceptUseCase(
            messageRepository = messageRepository,
            contactRepository = ContactRepositoryImpl(database.contactDao(), conversationDao, database.contactPictureDao(), com.nyx.nyxchat.data.attachments.transfer.InlineTransactionRunner),
            contactVerification = ContactVerificationRepositoryImpl(
                conversationDao,
                database.contactDao(),
                database.messageControlOutboxDao(),
                database.ratchetDao(),
                object : DatabaseTransactionRunner {
                    override suspend fun <R> invoke(block: suspend () -> R): R = block()
                },
                mock(),
                mock(),
                mock(),
                dagger.Lazy<com.nyx.nyxchat.domain.invite.repository.InviteRepository> { mock() },
            ),
            applyDefaultChatTimer = mock(),
            owePeerProfile = mock(),
            receiveDids = mock(),
        )

        val webSocketManager = WebSocketManager(
            okHttpClient = mock<OkHttpClient>(),
            userPreferences = mock<UserPreferences>(),
            naviaManager = pipelineNavia,
            mediatorDidRepository = mediatorDidRepository,
            inboxJournalDao = dagger.Lazy { database.inboxJournalDao() },
            ackTracker = AckTracker(),
            controlCorrelator = ControlCorrelator(),
            lockDeadlineCheck = { false },
            engagedCallHook = NoEngagedCallHook(),
            keyGate = com.nyx.nyxchat.openKeyGate(),
            isInForeground = { true },
            coroutineScope = scope,
        )
        val invitationHandler = IncomingInvitationHandler(
            processIncomingInvitationUseCase = processIncomingInvitationUseCase,
            processInviteAcceptUseCase = acceptUseCase,
            inviteRepository = mock<com.nyx.nyxchat.domain.invite.repository.InviteRepository>(),
            invitationPrompter = mock<InvitationPrompter>(),
            incomingNotifier = mock<IncomingNotifier>(),
            flushControlOutbox = mock(),
            scope = scope,
        )
        receiptQueue = testReceiptBatcher(messageRepository, scope)
        val chatMessageHandler = IncomingChatMessageHandler(
            messageRepository = messageRepository,
            groupRepository = groupRepository,
            incomingNotifier = mock<IncomingNotifier>(),
            receipts = receiptQueue,
            pendingFrames = mock(),
        )
        WebSocketInitializer(
            authStateManager = authStateManager,
            connectWebSocketUseCase = connectWebSocketUseCase,
            disconnectWebSocketUseCase = mock<DisconnectWebSocketUseCase>(),
            webSocketRepository = WebSocketRepositoryImpl(webSocketManager = webSocketManager, mailboxLinks = dagger.Lazy { mock() }),
            incomingInvitationHandler = dagger.Lazy { invitationHandler },
            incomingChatMessageHandler = dagger.Lazy { chatMessageHandler },
            incomingGroupMessageHandler = dagger.Lazy { incomingGroupMessageHandler },
            incomingWhistleMessageHandler = dagger.Lazy { mock<IncomingWhistleMessageHandler>() },
            incomingDeliveredReceiptHandler = dagger.Lazy { mock<IncomingDeliveredReceiptHandler>() },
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

    /** Room's own DAO, with the accept's PENDING → ACTIVE write held for [delayMs]. */
    private fun slowAccept(dao: ConversationDao, delayMs: Long): ConversationDao {
        if (delayMs == 0L) return dao
        return object : ConversationDao by dao {
            override suspend fun activateScan(conversationId: String, shown: Boolean, via: String, at: Long, pair: String?): Int {
                delay(delayMs)
                return dao.activateScan(conversationId, shown, via, at, pair)
            }
        }
    }

    /** An INVITE-ACCEPT from the peer addressed to [to], registered for the pipeline to unpack. */
    private fun acceptFrame(to: String): String {
        val n = unpackable.size
        val payload = "accept-jwe-$n"
        unpackable[payload] = unpackedOf(
            id = "accept-$n",
            msgType = TYPE_INVITE_ACCEPT,
            body = "{\"nonce\":\"9f86d081884c7d659a2feaa0c55ad015\",\"ime\":\"Bojana\"}",
            from = PEER_DID,
            to = listOf(to),
        )
        return "{\"delivery_id\":\"delivery-accept-$n\",\"json\":\"$payload\"}"
    }

    /** A PENDING DIRECT row for [PEER_DID], as a scan of its QR code writes it. */
    private suspend fun givenPendingRow(id: String, selfDid: String, peerName: String = "Bojana sa posla") {
        val now = System.currentTimeMillis()
        database.conversationDao().insertConversation(
            ConversationMapper.toEntity(
                Conversation(
                    id = id,
                    name = null,
                    participants = listOf(
                        Participant(PEER_DID, peerName, null, ParticipantRole.MEMBER, now, isCurrentUser = false),
                        Participant(selfDid, "Sara", null, ParticipantRole.MEMBER, now, isCurrentUser = true),
                    ),
                    lastMessage = null,
                    unreadCount = 0,
                    isPinned = false,
                    createdAt = now,
                    updatedAt = now,
                    type = ConversationType.DIRECT,
                    status = ConversationStatus.PENDING,
                    avatarUrl = null,
                ),
            ),
        )
    }
}

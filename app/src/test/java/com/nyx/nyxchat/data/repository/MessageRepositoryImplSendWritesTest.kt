package com.nyx.nyxchat.data.repository

import android.util.Log
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.nyx.nyxchat.data.attachments.transfer.NoOutgoingAttachments
import com.nyx.nyxchat.data.devices.DeviceDirectory
import com.nyx.nyxchat.data.local.database.AppDatabase
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.data.local.database.entity.SyncOutboxEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.local.database.mapper.MessageMapper
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.navia.MediatorAuthAdvertiser
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.sync.RecordingStore
import com.nyx.nyxchat.data.sync.SyncOutbox
import com.nyx.nyxchat.domain.control.ControlWire
import com.nyx.nyxchat.domain.control.PeerFrameFollower
import com.nyx.nyxchat.domain.control.WireResult
import com.nyx.nyxchat.domain.message.DeliveredReceiptQueue
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.sync.SentSync
import com.nyx.nyxchat.routed
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/**
 * Tests for what [MessageRepositoryImpl]'s send paths write: the forwards of a message and nothing else
 * (`docs/protocols/push.md`, "Advertise attributes and hints"), and the receipts owed to the peer, released right behind
 * them. Also the re-advertise a mute, a delete, a PENDING row's removal and a conversation turning ACTIVE ask for.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class MessageRepositoryImplSendWritesTest {

    private companion object {
        const val DIRECT_ID = "direct-1"
        const val WHISTLE_ID = "whistle-1"
        const val GROUP_ID = "group-1"
        const val OUR_DID = "did:peer:2.Ez6LSourPairwise"
        const val BOB_DID = "did:peer:2.Ez6LSbobPairwise"
        const val OUR_GROUP_DID = "did:peer:2.Ez6LSourGroup"
        const val MESSAGE_ID = "message-1"
    }

    private val messageDao: MessageDao = mock()
    private val conversationDao: ConversationDao = mock()
    private val groupMemberDao: GroupMemberDao = mock()
    private val naviaManager: NaviaManager = mock()
    private val webSocketRepository: WebSocketRepository = mock()
    private val groupRepository: GroupRepository = mock {
        // Every member a test lists was in the group when its messages were written
        onBlocking { getMembersJoinedAfter(any(), any()) } doReturn emptyList()
    }
    private val advertiser: MediatorAuthAdvertiser = mock()
    private val receipts: DeliveredReceiptQueue = mock()
    private val follower: PeerFrameFollower = mock()
    private val wire = com.nyx.nyxchat.data.whistle.FakeWhistleWire()

    private val transaction = object : DatabaseTransactionRunner {
        override suspend fun <R> invoke(block: suspend () -> R): R = block()
    }

    private val repository = MessageRepositoryImpl(
        messageDao = messageDao,
        conversationDao = conversationDao,
        groupMemberDao = groupMemberDao,
        groupInviteDao = mock(),
        groupRosterOutboxDao = mock(),
        contactDao = mock(),
        naviaManager = naviaManager,
        webSocketRepository = webSocketRepository,
        groupRepository = groupRepository,
        transaction = transaction,
        mediatorAuthAdvertiser = advertiser,
        chatDeleteOutboxDao = org.mockito.kotlin.mock(),
        outgoingAttachments = NoOutgoingAttachments,
        whistleWire = wire,
        receipts = receipts,
        followers = dagger.Lazy { follower },
        sync = dagger.Lazy { sentSync },
    )

    private var sentSync: SentSync = SentSync.None

    @Before
    fun setUp() = runBlocking {
        whenever(webSocketRepository.isConnected).thenReturn(MutableStateFlow(true))
        runBlocking { whenever(webSocketRepository.hasMailboxRoute(anyOrNull())).thenReturn(false) }
        whenever(webSocketRepository.updateRequired).thenReturn(MutableStateFlow(null))
        whenever(webSocketRepository.awaitConnected(any())).thenReturn(true)
        whenever(messageDao.transitionStatus(any(), any(), any())).thenReturn(1)
        whenever(messageDao.getFailedMessages()).thenReturn(emptyList())
        messageDao.stubEmptyRecipientRows()
        whenever(messageDao.moveMessagesToConversation(any(), any())).thenReturn(0)
        // No other row lists a deleted conversation's peers, so the delete forgets their features
        whenever(groupMemberDao.getGroupDidsOutside(any())).thenReturn(emptyList())
        whenever(conversationDao.getParticipantsOfOtherConversations(any())).thenReturn(emptyList())
        // A forward packs to "forward:<its recipient>"
        whenever(naviaManager.packRouted(any(), any(), any())).thenAnswer { invocation ->
            routed("forward:" + invocation.getArgument<String>(2))
        }
        whenever(naviaManager.packRoutedIfOpen(any(), any(), any())).thenReturn(routed("receipt"))
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(pairwise(DIRECT_ID, ConversationType.DIRECT))
        whenever(conversationDao.getConversationById(WHISTLE_ID)).thenReturn(pairwise(WHISTLE_ID, ConversationType.WHISTLE))
        whenever(conversationDao.getConversationById(GROUP_ID)).thenReturn(group())
        whenever(groupRepository.getOurGroupDid(GROUP_ID)).thenReturn(OUR_GROUP_DID)
        Unit
    }

    // 1:1

    @Test
    fun `a 1-to-1 message writes only its forward`() = runTest {
        val sent = repository.sendMessage(message(DIRECT_ID))

        assertEquals(MessageStatus.SENT, sent.status)
        verify(webSocketRepository).sendRouted(routed("forward:$BOB_DID"))
        verify(naviaManager, never()).packDirect(any(), any(), any())
    }

    @Test
    fun `a message settles as sent while a hand-over to a linked device holds the sync pass`() = runBlocking {
        val database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AppDatabase::class.java).allowMainThreadQueries().build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dao = database.deviceDao()
        dao.putOwnDevice(OwnDeviceEntity("desktop", "Mac", "desktop", main = false, "did:peer:2.ourLink", "did:peer:2.theirLink"))
        dao.enqueueSync(SyncOutboxEntity(ownDeviceId = "desktop", item = """{"t":"read","conv":"other","until":1}""", queuedAt = 1L))
        val holding = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val wire = object : ControlWire {
            override suspend fun send(envelope: String, from: String, to: String, dial: Boolean): WireResult {
                holding.complete(Unit)
                release.await()
                return WireResult.ACKED
            }
        }
        val outbox = SyncOutbox(dao, DeviceDirectory(dao), RecordingStore(), wire, scope = scope) { 2L }
        sentSync = outbox
        try {
            scope.launch { outbox.flush() }
            holding.await()

            val sent = withTimeoutOrNull(5_000) { repository.sendMessage(message(DIRECT_ID)) }

            assertEquals(MessageStatus.SENT, sent?.status)
            assertEquals(listOf("read", "sent"), dao.syncItemsOf("desktop").map { JSONObject(it.item).getString("t") })
        } finally {
            release.complete(Unit)
            scope.coroutineContext.job.children.forEach { it.join() }
            scope.cancel()
            database.close()
        }
    }

    @Test
    fun `messages stored for sending are written SENDING and leave only when asked, one by one`() = runTest {
        val stored = repository.storeForSending(listOf(message(DIRECT_ID), message(GROUP_ID).copy(id = "message-2", wireId = "message-2")))

        assertEquals(listOf(MessageStatus.SENDING, MessageStatus.SENDING), stored.map { it.status })
        verify(messageDao, times(2)).insertMessage(any())
        verify(webSocketRepository, never()).sendRouted(any())

        whenever(messageDao.getMessageById(MESSAGE_ID)).thenReturn(MessageMapper.toEntity(stored.first()))
        repository.sendStored(MESSAGE_ID)

        verify(webSocketRepository).sendRouted(routed("forward:$BOB_DID"))
    }

    @Test
    fun `a whistle message is not written on the main socket`() = runTest {
        repository.sendMessage(message(WHISTLE_ID))

        verify(webSocketRepository, never()).sendRouted(any())
        verify(naviaManager, never()).packDirect(any(), any(), any())
    }

    @Test
    fun `an outbox resend writes only its forward`() = runTest {
        whenever(messageDao.getMessageById(MESSAGE_ID)).thenReturn(MessageMapper.toEntity(message(DIRECT_ID).copy(status = MessageStatus.FAILED)))

        repository.resendMessage(MESSAGE_ID)

        verify(webSocketRepository).sendRouted(routed("forward:$BOB_DID"))
        verify(naviaManager, never()).packDirect(any(), any(), any())
    }

    @Test
    fun `a 1-to-1 message the mediator does not ACK goes FAILED`() = runTest {
        whenever(webSocketRepository.sendRouted(any())).thenThrow(IllegalStateException("socket closed"))

        val sent = repository.sendMessage(message(DIRECT_ID))

        assertEquals(MessageStatus.FAILED, sent.status)
    }

    @Test
    fun `a delivered receipt is written on its own, never beside a message`() = runTest {
        repository.sendDeliveredReceipt(DIRECT_ID, BOB_DID, listOf("their-message"))

        verify(webSocketRepository).sendRoutedUnconfirmed(routed("receipt"))
        verify(naviaManager, never()).packDirect(any(), any(), any())
    }

    // receipts that ride behind a message

    @Test
    fun `a 1-to-1 message the mediator took releases the receipts owed to its recipient`() = runTest {
        repository.sendMessage(message(DIRECT_ID))

        verify(receipts).releaseBehind(DIRECT_ID, BOB_DID)
    }

    @Test
    fun `a 1-to-1 message the mediator took on a mailbox link releases the receipts owed to its recipient`() = runTest {
        wire.accounts = setOf(OUR_DID)

        repository.sendMessage(message(DIRECT_ID))

        verify(receipts).releaseBehind(DIRECT_ID, BOB_DID)
    }

    @Test
    fun `a 1-to-1 message the mediator took on a mailbox link releases the quiet frames owed to its recipient`() = runTest {
        wire.accounts = setOf(OUR_DID)

        repository.sendMessage(message(DIRECT_ID))

        verify(follower).releaseBehind(BOB_DID)
    }

    @Test
    fun `a 1-to-1 message that failed releases no receipt`() = runTest {
        whenever(webSocketRepository.sendRouted(any())).thenThrow(IllegalStateException("socket closed"))

        repository.sendMessage(message(DIRECT_ID))

        verify(receipts, never()).releaseBehind(any(), any())
    }

    // groups

    @Test
    fun `a group message writes one forward per member, in order, and nothing else`() = runTest {
        val members = (1..10).map { "did:peer:2.Ez6LSmember$it" }
        whenever(groupRepository.getOtherMemberDids(GROUP_ID)).thenReturn(members)

        val sent = repository.sendMessage(message(GROUP_ID))

        assertEquals(MessageStatus.SENT, sent.status)
        val order = inOrder(webSocketRepository)
        members.forEach { order.verify(webSocketRepository).sendRouted(routed("forward:$it")) }
        verify(naviaManager, never()).packDirect(any(), any(), any())
    }

    @Test
    fun `a group message releases the receipts owed to each member whose copy the mediator took`() = runTest {
        val (a, b) = listOf("did:peer:2.Ez6LSa", "did:peer:2.Ez6LSb")
        whenever(groupRepository.getOtherMemberDids(GROUP_ID)).thenReturn(listOf(a, b))
        whenever(webSocketRepository.sendRouted(routed("forward:$b"))).thenThrow(IllegalStateException("socket closed"))

        repository.sendMessage(message(GROUP_ID))

        verify(receipts).releaseBehind(GROUP_ID, a)
        verify(receipts, never()).releaseBehind(GROUP_ID, b)
    }

    @Test
    fun `a group message that reaches some members counts the copies that went`() = runTest {
        whenever(groupRepository.getOtherMemberDids(GROUP_ID)).thenReturn(listOf("did:peer:2.Ez6LSa", "did:peer:2.Ez6LSb"))
        // The first copy was ACKed, the second was not
        whenever(webSocketRepository.sendRouted(routed("forward:did:peer:2.Ez6LSb"))).thenThrow(IllegalStateException("socket closed"))

        assertEquals(MessageStatus.SENT, repository.sendMessage(message(GROUP_ID)).status)

        // ...and none at all is FAILED
        whenever(webSocketRepository.sendRouted(any())).thenThrow(IllegalStateException("socket closed"))
        assertEquals(MessageStatus.FAILED, repository.sendMessage(message(GROUP_ID)).status)
    }

    @Test
    fun `a group message moves only the recipients whose copy it ACKed to SENT`() = runTest {
        whenever(groupRepository.getOtherMemberDids(GROUP_ID)).thenReturn(listOf("did:peer:2.Ez6LSa", "did:peer:2.Ez6LSb"))
        whenever(webSocketRepository.sendRouted(routed("forward:did:peer:2.Ez6LSb"))).thenThrow(IllegalStateException("socket closed"))

        repository.sendMessage(message(GROUP_ID))

        // The first copy's recipient is SENT, and the second's row is left for the closing FAILED
        verify(messageDao).transitionRecipientStatus(eq(MESSAGE_ID), eq("did:peer:2.Ez6LSa"), eq(listOf("SENDING")), eq("SENT"), any())
        verify(messageDao, never()).transitionRecipientStatus(eq(MESSAGE_ID), eq("did:peer:2.Ez6LSb"), any(), eq("SENT"), any())
        verify(messageDao).failSendingRecipients(eq(MESSAGE_ID), any())
    }

    @Test
    fun `a group copy that fails to pack or to send is logged without a DID or the error's text`() = runTest {
        // Given a's copy fails to pack and b's fails to send, each error naming a DID
        val (a, b) = listOf("did:peer:2.Ez6LSa", "did:peer:2.Ez6LSb")
        whenever(groupRepository.getOtherMemberDids(GROUP_ID)).thenReturn(listOf(a, b))
        whenever(naviaManager.packRouted(any(), any(), eq(a))).thenThrow(IllegalStateException("unknown did $a"))
        whenever(webSocketRepository.sendRouted(routed("forward:$b"))).thenThrow(IllegalStateException("socket closed for $b"))

        // When
        repository.sendMessage(message(GROUP_ID))

        // Then both failures are logged by the exception's type only, with no throwable attached:
        // Logger.e is kept in release builds, and a debug build prints a throwable unsanitised
        val errors = ShadowLog.getLogsForTag("CHAT_MESSAGE_FLOW").filter { it.type == Log.ERROR }
        assertTrue(errors.map { it.msg }.contains("Failed to pack a group message copy: IllegalStateException"))
        assertTrue(errors.map { it.msg }.contains("Failed to send a group message copy: IllegalStateException"))
        assertTrue("Expected no DID in $errors", errors.none { it.msg.contains("did:") })
        assertTrue("Expected no throwable on $errors", errors.all { it.throwable == null })
    }

    // changes that re-advertise

    @Test
    fun `a mute with no end starting or ending re-advertises our DID in the conversation`() = runTest {
        whenever(conversationDao.getConversationById(GROUP_ID)).thenReturn(group().copy(mutedUntil = Long.MAX_VALUE))

        repository.setConversationMuted(DIRECT_ID, mutedUntil = Long.MAX_VALUE)
        repository.setConversationMuted(GROUP_ID, mutedUntil = null)

        verify(conversationDao).updateMutedUntil(DIRECT_ID, Long.MAX_VALUE)
        verify(advertiser).advertiseLater(OUR_DID)
        verify(advertiser).advertiseLater(OUR_GROUP_DID)
    }

    @Test
    fun `a timed mute, set or cleared, advertises nothing`() = runTest {
        whenever(conversationDao.getConversationById(GROUP_ID)).thenReturn(group().copy(mutedUntil = 9_000L))

        repository.setConversationMuted(DIRECT_ID, mutedUntil = 9_000L)
        repository.setConversationMuted(GROUP_ID, mutedUntil = null)

        org.mockito.kotlin.verifyNoInteractions(advertiser)
    }

    @Test
    fun `deleting a conversation re-advertises our DID in it once the delete is done`() = runTest {
        whenever(groupMemberDao.getOurGroupDid(GROUP_ID)).thenReturn(OUR_GROUP_DID)
        whenever(groupMemberDao.getOtherMemberDids(GROUP_ID)).thenReturn(emptyList())

        repository.deleteConversation(DIRECT_ID)
        repository.deleteConversation(GROUP_ID)

        val order = inOrder(conversationDao, advertiser)
        order.verify(conversationDao).deleteConversationById(DIRECT_ID)
        order.verify(advertiser).advertiseLater(OUR_DID)
        order.verify(conversationDao).deleteConversationById(GROUP_ID)
        order.verify(advertiser).advertiseLater(OUR_GROUP_DID)
        verify(messageDao).deleteRelayedStateIn(DIRECT_ID)
    }

    @Test
    fun `a PENDING DIRECT row the accept removes re-advertises its DID`() = runTest {
        val pendingDid = "did:peer:2.Ez6LSsecondScan"
        whenever(conversationDao.getConversationById("pending-1")).thenReturn(
            pairwise("pending-1", ConversationType.DIRECT, status = ConversationStatus.PENDING, ours = pendingDid),
        )

        assertTrue(repository.removePendingDirectConversation("pending-1", moveMessagesTo = DIRECT_ID))

        verify(advertiser).advertiseLater(pendingDid)
    }

    @Test
    fun `a conversation that turns ACTIVE re-advertises our DID in it, and a lost compare-and-set does not`() = runTest {
        whenever(conversationDao.updateStatusIfMatches(DIRECT_ID, ConversationStatus.PENDING.name, ConversationStatus.ACTIVE.name)).thenReturn(1)

        assertTrue(repository.updateConversationStatusWithLock(DIRECT_ID, ConversationStatus.PENDING, ConversationStatus.ACTIVE))
        verify(advertiser).advertiseLater(OUR_DID)

        whenever(conversationDao.updateStatusIfMatches(DIRECT_ID, ConversationStatus.PENDING.name, ConversationStatus.ACTIVE.name)).thenReturn(0)
        repository.updateConversationStatusWithLock(DIRECT_ID, ConversationStatus.PENDING, ConversationStatus.ACTIVE)
        verify(advertiser, times(1)).advertiseLater(any())
    }

    @Test
    fun `a status set outright re-advertises our DID in the conversation`() = runTest {
        repository.updateConversationStatus(WHISTLE_ID, ConversationStatus.CLOSED)

        verify(conversationDao).updateStatus(WHISTLE_ID, ConversationStatus.CLOSED.name)
        verify(advertiser).advertiseLater(OUR_DID)
    }

    private fun message(conversationId: String) = Message(
        id = MESSAGE_ID,
        conversationId = conversationId,
        senderId = OUR_DID,
        content = "zdravo",
        timestamp = 1_000L,
        status = MessageStatus.SENDING,
        type = MessageType.TEXT,
    )

    private fun pairwise(
        id: String,
        type: ConversationType,
        status: ConversationStatus = ConversationStatus.ACTIVE,
        ours: String = OUR_DID,
    ): ConversationEntity = ConversationMapper.toEntity(
        Conversation(
            id = id,
            name = "Bob",
            participants = listOf(participant(ours, isCurrentUser = true), participant(BOB_DID, isCurrentUser = false)),
            lastMessage = null,
            unreadCount = 0,
            isPinned = false,
            createdAt = 0L,
            updatedAt = 0L,
            type = type,
            status = status,
            avatarUrl = null,
        ),
    )

    private fun group(): ConversationEntity = ConversationMapper.toEntity(
        Conversation(
            id = GROUP_ID,
            name = "Projekat",
            participants = listOf(participant(OUR_GROUP_DID, isCurrentUser = true)),
            lastMessage = null,
            unreadCount = 0,
            isPinned = false,
            createdAt = 0L,
            updatedAt = 0L,
            type = ConversationType.GROUP,
            status = ConversationStatus.ACTIVE,
            avatarUrl = null,
        ),
    )

    private fun participant(did: String, isCurrentUser: Boolean) = Participant(
        userId = did,
        displayName = if (isCurrentUser) "Alice" else "Bob",
        avatarUrl = null,
        role = ParticipantRole.MEMBER,
        joinedAt = 0L,
        isCurrentUser = isCurrentUser,
    )
}

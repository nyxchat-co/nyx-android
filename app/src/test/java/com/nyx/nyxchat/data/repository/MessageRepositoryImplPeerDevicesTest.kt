package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.attachments.transfer.NoOutgoingAttachments
import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.database.entity.MessageRecipientEntity
import com.nyx.nyxchat.data.local.database.entity.MessageRecipientStatus
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.ratchet.RatchetNoSessionException
import com.nyx.nyxchat.domain.control.PeerFrameFollower
import com.nyx.nyxchat.domain.devices.PeerDevices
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
import com.nyx.nyxchat.routed
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A peer with linked devices is sent one copy per device, each with a recipient row of its own (protocol 2.7). */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class MessageRepositoryImplPeerDevicesTest {

    private companion object {
        const val DIRECT_ID = "direct-1"
        const val GROUP_ID = "group-1"
        const val OUR_DID = "did:key:zOurPairwise000000000"
        const val OUR_DEVICE = "did:key:zOurLinkedDevice000000"
        const val BOB = "did:key:zBobPairwise000000000"
        const val BOB_PHONE = "did:key:zBobPhone00000000000000"
        const val BOB_DESKTOP = "did:key:zBobDesktop0000000000"
        const val OUR_GROUP_DID = "did:key:zOurGroupDid000000000"
        const val CAROL = "did:key:zCarolGroupDid0000000"
        const val CAROL_TABLET = "did:key:zCarolTablet0000000000"
        const val MESSAGE_ID = "message-1"
    }

    private val messageDao: MessageDao = mock()
    private val naviaManager: NaviaManager = mock()
    private val webSocketRepository: WebSocketRepository = mock()
    private val groupRepository: GroupRepository = mock {
        // Every member a test lists was in the group when its messages were written
        onBlocking { getMembersJoinedAfter(any(), any()) } doReturn emptyList()
    }
    private val conversationDao: com.nyx.nyxchat.data.local.database.dao.ConversationDao = mock()
    private val receipts: DeliveredReceiptQueue = mock()
    private val follower: PeerFrameFollower = mock()
    private val sync: com.nyx.nyxchat.domain.sync.SentSync = mock()

    private val linked = mapOf(BOB to listOf(BOB_PHONE, BOB_DESKTOP), CAROL to listOf(CAROL_TABLET))
    private val devices = object : PeerDevices {
        override suspend fun fanOut(roots: List<String>): Map<String, String> = LinkedHashMap<String, String>().also { all ->
            for (root in roots) {
                all[root] = root
                linked[root].orEmpty().forEach { all[it] = root }
            }
        }

        override suspend fun linkedOf(root: String): List<String> = linked[root].orEmpty()

        override suspend fun rootOf(did: String): String = if (did == OUR_DEVICE) OUR_DID else linked.entries.firstOrNull { did in it.value }?.key ?: did
    }

    private val inline = object : DatabaseTransactionRunner {
        override suspend fun <R> invoke(block: suspend () -> R): R = block()
    }

    private lateinit var repository: MessageRepositoryImpl

    @Before
    fun setUp() {
        whenever(webSocketRepository.isConnected).thenReturn(MutableStateFlow(true))
        whenever(webSocketRepository.updateRequired).thenReturn(MutableStateFlow(null))
        runBlocking {
            whenever(webSocketRepository.hasMailboxRoute(anyOrNull())).thenReturn(false)
            whenever(webSocketRepository.awaitConnected(any())).thenReturn(true)
            whenever(messageDao.transitionStatus(any(), any(), any())).thenReturn(1)
            messageDao.stubEmptyRecipientRows()
            whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directChat())
            whenever(conversationDao.getConversationById(GROUP_ID)).thenReturn(groupChat())
            whenever(groupRepository.getOurGroupDid(GROUP_ID)).thenReturn(OUR_GROUP_DID)
            whenever(groupRepository.getOtherMemberDids(GROUP_ID)).thenReturn(listOf(CAROL))
            whenever(naviaManager.packRouted(any(), any(), any())).thenAnswer { routed("packed-${it.arguments[2]}") }
        }
        repository = MessageRepositoryImpl(
            messageDao = messageDao,
            conversationDao = conversationDao,
            groupMemberDao = mock(),
            groupInviteDao = mock(),
            groupRosterOutboxDao = mock(),
            contactDao = mock(),
            naviaManager = naviaManager,
            webSocketRepository = webSocketRepository,
            groupRepository = groupRepository,
            transaction = inline,
            mediatorAuthAdvertiser = mock(),
            chatDeleteOutboxDao = mock(),
            outgoingAttachments = NoOutgoingAttachments,
            whistleWire = com.nyx.nyxchat.data.whistle.NoWhistleWire,
            receipts = receipts,
            followers = dagger.Lazy { follower },
            devices = devices,
            sync = dagger.Lazy { sync },
        )
    }

    @Test
    fun `a direct message goes to the root and to each device, each with a recipient row`() = runTest {
        val result = repository.sendMessage(message(DIRECT_ID, OUR_DID))

        assertEquals(MessageStatus.SENT, result.status)
        val to = argumentCaptor<String>()
        verify(naviaManager, times(3)).packRouted(any(), eq(OUR_DID), to.capture())
        assertEquals(listOf(BOB, BOB_PHONE, BOB_DESKTOP), to.allValues)
        val rows = argumentCaptor<List<MessageRecipientEntity>>()
        verify(messageDao).insertRecipients(rows.capture())
        assertEquals(listOf(BOB, BOB_PHONE, BOB_DESKTOP), rows.firstValue.map { it.recipientDid })
    }

    @Test
    fun `one copy the mediator takes settles the message, whichever device it was for`() = runTest {
        whenever(webSocketRepository.sendRouted(routed("packed-$BOB"))).thenThrow(IllegalStateException("socket closed"))
        whenever(webSocketRepository.sendRouted(routed("packed-$BOB_PHONE"))).thenThrow(IllegalStateException("socket closed"))

        val result = repository.sendMessage(message(DIRECT_ID, OUR_DID))

        assertEquals(MessageStatus.SENT, result.status)
        verify(messageDao).failSendingRecipients(eq(MESSAGE_ID), any())
    }

    @Test
    fun `a device with no session waits as AWAITING_SESSION while the other copies go`() = runTest {
        whenever(naviaManager.packRouted(any(), any(), eq(BOB_DESKTOP))).thenAnswer { throw RatchetNoSessionException() }

        val result = repository.sendMessage(message(DIRECT_ID, OUR_DID))

        assertEquals(MessageStatus.SENT, result.status)
        verify(messageDao).transitionRecipientStatus(eq(MESSAGE_ID), eq(BOB_DESKTOP), any(), eq(MessageRecipientStatus.AWAITING_SESSION.name), any())
        verify(webSocketRepository, times(2)).sendRouted(any())
    }

    @Test
    fun `a message no device has a session for stays sending and is not failed`() = runTest {
        whenever(naviaManager.packRouted(any(), any(), any())).thenAnswer { throw RatchetNoSessionException() }
        whenever(messageDao.getRecipients(MESSAGE_ID)).thenReturn(
            listOf(
                MessageRecipientEntity(MESSAGE_ID, BOB, MessageRecipientStatus.AWAITING_SESSION.name, 1L),
                MessageRecipientEntity(MESSAGE_ID, BOB_PHONE, MessageRecipientStatus.AWAITING_SESSION.name, 1L),
            ),
        )

        val result = repository.sendMessage(message(DIRECT_ID, OUR_DID))

        assertEquals(MessageStatus.SENDING, result.status)
        verify(messageDao, never()).transitionStatus(any(), any(), eq(MessageStatus.FAILED.name))
    }

    @Test
    fun `a message written on a linked device before the chat had a DID there goes out once that DID has its session`() = runTest {
        val waiting = MessageEntity(id = MESSAGE_ID, wireId = MESSAGE_ID, conversationId = DIRECT_ID, senderId = OUR_DID, content = "zdravo", timestamp = 1_000L, status = MessageStatus.SENDING.name, type = MessageType.TEXT.name)
        whenever(conversationDao.findAnyConversationCandidates(BOB)).thenReturn(listOf(directChat()))
        whenever(messageDao.getStaleSendingMessages(any())).thenReturn(listOf(waiting))
        whenever(messageDao.getMessageById(MESSAGE_ID)).thenReturn(waiting)
        whenever(messageDao.getAwaitingRecipientRows(any())).thenReturn(emptyList())
        whenever(messageDao.getFailedMessages()).thenReturn(emptyList())

        repository.flushAwaitingSession(OUR_DEVICE, BOB)

        verify(webSocketRepository).sendRouted(routed("packed-$BOB"))
    }

    @Test
    fun `a direct message that reached one device lists again while a device still on the list owes a copy, and not for a device that left`() = runTest {
        val sent = MessageEntity(id = MESSAGE_ID, wireId = MESSAGE_ID, conversationId = DIRECT_ID, senderId = OUR_DID, content = "zdravo", timestamp = 1_000L, status = MessageStatus.SENT.name, type = MessageType.TEXT.name)
        whenever(messageDao.getFailedMessages()).thenReturn(emptyList())
        whenever(messageDao.getMessagesWithFailedRecipients()).thenReturn(emptyList())
        whenever(messageDao.getDirectMessagesWithFailedRecipients()).thenReturn(listOf(sent))

        whenever(messageDao.getRecipients(MESSAGE_ID)).thenReturn(listOf(MessageRecipientEntity(MESSAGE_ID, BOB_DESKTOP, MessageRecipientStatus.FAILED.name, 1L)))
        assertEquals(listOf(MESSAGE_ID), repository.getFailedMessages().map { it.id })

        whenever(messageDao.getRecipients(MESSAGE_ID)).thenReturn(listOf(MessageRecipientEntity(MESSAGE_ID, "did:key:zBobGone00000000", MessageRecipientStatus.FAILED.name, 1L)))
        assertEquals(emptyList<String>(), repository.getFailedMessages().map { it.id })
    }

    @Test
    fun `a replay to the failed devices that reaches one tells the other devices of the account`() = runTest {
        val sent = MessageEntity(id = MESSAGE_ID, wireId = MESSAGE_ID, conversationId = DIRECT_ID, senderId = OUR_DID, content = "zdravo", timestamp = 1_000L, status = MessageStatus.SENT.name, type = MessageType.TEXT.name)
        whenever(messageDao.getMessageById(MESSAGE_ID)).thenReturn(sent)
        whenever(messageDao.getRecipients(MESSAGE_ID)).thenReturn(listOf(MessageRecipientEntity(MESSAGE_ID, BOB_DESKTOP, MessageRecipientStatus.FAILED.name, 1L)))
        whenever(messageDao.transitionRecipientStatus(any(), any(), any(), any(), any())).thenReturn(1)

        repository.resendFailedRecipients(MESSAGE_ID)

        verify(sync).sent(eq(DIRECT_ID), any(), eq(1_000L), anyOrNull())
    }

    @Test
    fun `the receipts and the quiet rows owed to a device go behind the copy that device took`() = runTest {
        repository.sendMessage(message(DIRECT_ID, OUR_DID))

        for (did in listOf(BOB, BOB_PHONE, BOB_DESKTOP)) {
            verify(receipts).releaseBehind(DIRECT_ID, did)
            verify(follower).releaseBehind(did)
        }
    }

    @Test
    fun `a group message goes to each member and each device of a member`() = runTest {
        val result = repository.sendMessage(message(GROUP_ID, OUR_GROUP_DID))

        assertEquals(MessageStatus.SENT, result.status)
        val to = argumentCaptor<String>()
        verify(naviaManager, times(2)).packRouted(any(), eq(OUR_GROUP_DID), to.capture())
        assertEquals(listOf(CAROL, CAROL_TABLET), to.allValues)
    }

    private fun message(conversationId: String, from: String) = Message(
        id = MESSAGE_ID,
        conversationId = conversationId,
        senderId = from,
        content = "zdravo",
        timestamp = 1_000L,
        status = MessageStatus.SENDING,
        type = MessageType.TEXT,
    )

    private fun directChat(): ConversationEntity = chat(DIRECT_ID, ConversationType.DIRECT, OUR_DID, BOB)

    private fun groupChat(): ConversationEntity = chat(GROUP_ID, ConversationType.GROUP, OUR_GROUP_DID, CAROL)

    private fun chat(id: String, type: ConversationType, ours: String, theirs: String): ConversationEntity = ConversationMapper.toEntity(
        Conversation(
            id = id,
            name = "Chat",
            participants = listOf(participant(ours, true), participant(theirs, false)),
            lastMessage = null,
            unreadCount = 0,
            isPinned = false,
            createdAt = 0L,
            updatedAt = 0L,
            type = type,
            status = ConversationStatus.ACTIVE,
            avatarUrl = null,
        ),
    )

    private fun participant(did: String, current: Boolean) = Participant(
        userId = did,
        displayName = "n",
        avatarUrl = null,
        role = ParticipantRole.MEMBER,
        joinedAt = 0L,
        isCurrentUser = current,
    )
}

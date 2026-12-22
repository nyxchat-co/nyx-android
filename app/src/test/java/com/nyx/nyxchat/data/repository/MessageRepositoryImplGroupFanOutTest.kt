package com.nyx.nyxchat.data.repository

import android.util.Log
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.attachments.transfer.NoOutgoingAttachments
import com.nyx.nyxchat.data.local.database.dao.ContactDao
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.GroupInviteDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.local.database.mapper.MessageMapper
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.navia.WireLimits
import com.nyx.nyxchat.domain.control.PeerFrameFollower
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
import com.nyx.nyxchat.domain.websocket.model.FrameTooLargeException
import com.nyx.nyxchat.routed
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/**
 * Unit tests for group fan-out in [MessageRepositoryImpl].
 *
 * DIDComm has no group key, so one group message is N pairwise encryptions. The behaviour worth
 * pinning is what happens when only some of them land: the message is still on its way to
 * somebody, so marking it FAILED would push the user into resending it to members who already
 * have it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class MessageRepositoryImplGroupFanOutTest {

    private companion object {
        const val GROUP_ID = "group-uuid-1"
        const val DIRECT_ID = "direct-conversation-1"
        const val OUR_GROUP_DID = "did:key:zOurGroupDid000000000"
        const val BOB_GROUP_DID = "did:key:zBobGroupDid000000000"
        const val CAROL_GROUP_DID = "did:key:zCarolGroupDid0000000"
        const val DAVID_GROUP_DID = "did:key:zDavidGroupDid0000000"
        const val MESSAGE_ID = "message-uuid-1"
        const val CONTENT = "zdravo svima"
    }

    private val messageDao: MessageDao = mock()
    private val conversationDao: ConversationDao = mock()
    private val groupMemberDao: GroupMemberDao = mock()
    private val groupInviteDao: GroupInviteDao = mock()
    private val contactDao: ContactDao = mock()
    private val naviaManager: NaviaManager = mock()
    private val webSocketRepository: WebSocketRepository = mock()
    private val groupRepository: GroupRepository = mock {
        // Every member a test lists was in the group when its messages were written
        onBlocking { getMembersJoinedAfter(any(), any()) } doReturn emptyList()
    }
    private val follower: PeerFrameFollower = mock()

    /** Runs the block inline — the atomicity itself belongs to Room, not to this logic. */
    private val transaction = object : DatabaseTransactionRunner {
        override suspend fun <R> invoke(block: suspend () -> R): R = block()
    }

    private lateinit var repository: MessageRepositoryImpl

    @Before
    fun setup() {
        whenever(webSocketRepository.isConnected).thenReturn(MutableStateFlow(true))
        runBlocking { whenever(webSocketRepository.hasMailboxRoute(anyOrNull())).thenReturn(false) }
        whenever(webSocketRepository.updateRequired).thenReturn(MutableStateFlow(null))
        // Every settle is a compare-and-set; a bare mock would report that each one lost a race.
        runBlocking { whenever(messageDao.transitionStatus(any(), any(), any())).thenReturn(1) }
        runBlocking { messageDao.stubEmptyRecipientRows() }
        // An authenticated socket: the send paths' bounded wait for one returns at once.
        runBlocking { whenever(webSocketRepository.awaitConnected(any())).thenReturn(true) }
        repository = MessageRepositoryImpl(
            messageDao = messageDao,
            conversationDao = conversationDao,
            groupMemberDao = groupMemberDao,
            groupInviteDao = groupInviteDao,
            groupRosterOutboxDao = mock(),
            contactDao = contactDao,
            naviaManager = naviaManager,
            webSocketRepository = webSocketRepository,
            groupRepository = groupRepository,
            transaction = transaction,
            mediatorAuthAdvertiser = mock(),
            chatDeleteOutboxDao = org.mockito.kotlin.mock(),
            outgoingAttachments = NoOutgoingAttachments,
            whistleWire = com.nyx.nyxchat.data.whistle.NoWhistleWire,
            followers = dagger.Lazy { follower },
        )
    }

    @Test
    fun `should pack and send one copy per other member`() = runTest {
        // Given a group of four — us plus three others
        givenGroupConversation()
        whenever(groupRepository.getOtherMemberDids(GROUP_ID))
            .thenReturn(listOf(BOB_GROUP_DID, CAROL_GROUP_DID, DAVID_GROUP_DID))
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))

        // When
        val result = repository.sendMessage(groupMessage())

        // Then
        assertEquals(MessageStatus.SENT, result.status)
        val recipients = argumentCaptor<String>()
        verify(naviaManager, times(3)).packRouted(any(), eq(OUR_GROUP_DID), recipients.capture())
        assertEquals(listOf(BOB_GROUP_DID, CAROL_GROUP_DID, DAVID_GROUP_DID), recipients.allValues)
        verify(webSocketRepository, times(3)).sendRouted(routed("packed"))
        verify(messageDao).transitionStatus(MESSAGE_ID, listOf(MessageStatus.SENDING.name), MessageStatus.SENT.name)
    }

    @Test
    fun `should wait for a re-authenticating socket before packing the first copy`() = runTest {
        // Given a group whose socket is between the drop and the ACK of its new AUTH
        givenGroupConversation()
        whenever(groupRepository.getOtherMemberDids(GROUP_ID)).thenReturn(listOf(BOB_GROUP_DID, CAROL_GROUP_DID))
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))
        val socketBack = CompletableDeferred<Boolean>()
        whenever(webSocketRepository.awaitConnected(any())).doSuspendableAnswer { socketBack.await() }

        // When the user sends
        val sending = async { repository.sendMessage(groupMessage()) }
        runCurrent()

        // Then no copy is packed while the socket comes back
        verify(naviaManager, never()).packRouted(any(), any(), any())

        // When the socket authenticates
        socketBack.complete(true)

        // Then every copy goes out on this same attempt, after one wait for the whole fan-out
        assertEquals(MessageStatus.SENT, sending.await().status)
        verify(webSocketRepository).awaitConnected(AppConstants.WebSocket.SEND_WAIT_FOR_AUTH_MS)
        verify(webSocketRepository, times(2)).sendRouted(routed("packed"))
    }

    @Test
    fun `should hold a group message SENDING for the connection when the socket does not come back in time`() = runTest {
        // Given a socket that is still down when the bounded wait runs out
        givenGroupConversation()
        whenever(groupRepository.getOtherMemberDids(GROUP_ID)).thenReturn(listOf(BOB_GROUP_DID, CAROL_GROUP_DID))
        whenever(webSocketRepository.isConnected).thenReturn(MutableStateFlow(false))
        runBlocking { whenever(webSocketRepository.hasMailboxRoute(anyOrNull())).thenReturn(false) }
        whenever(webSocketRepository.awaitConnected(any())).thenReturn(false)
        whenever(messageDao.getFailedMessages()).thenReturn(emptyList())

        // When
        val result = repository.sendMessage(groupMessage())

        // Then the message stays SENDING with nothing packed, and the outbox gets it on the connection
        assertEquals(MessageStatus.SENDING, result.status)
        verify(messageDao, never()).transitionStatus(any(), any(), eq(MessageStatus.FAILED.name))
        verify(naviaManager, never()).packRouted(any(), any(), any())
        verify(webSocketRepository, never()).sendRouted(any())

        whenever(messageDao.getMessageById(MESSAGE_ID)).thenReturn(MessageMapper.toEntity(groupMessage().copy(status = MessageStatus.SENDING)))
        assertEquals(listOf(MESSAGE_ID), repository.heldOfflineMessages().map { it.id })
    }

    @Test
    fun `should send every copy under the same message id`() = runTest {
        // Given
        givenGroupConversation()
        whenever(groupRepository.getOtherMemberDids(GROUP_ID)).thenReturn(listOf(BOB_GROUP_DID, CAROL_GROUP_DID))
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))

        // When
        repository.sendMessage(groupMessage())

        // Then every recipient files the message under the id we used locally
        val envelopes = argumentCaptor<String>()
        verify(naviaManager, times(2)).packRouted(envelopes.capture(), any(), any())
        envelopes.allValues.forEach { envelope ->
            val json = JSONObject(envelope)
            assertEquals(MESSAGE_ID, json.getString("id"))
            assertEquals(CONTENT, json.getString("body"))
            assertEquals("https://example.org/protocols/basic/1.0/message", json.getString("type"))
        }
    }

    @Test
    fun `should mark message SENT when only some recipients succeed`() = runTest {
        // Given the send to Bob throws and the send to Carol succeeds
        givenGroupConversation()
        whenever(groupRepository.getOtherMemberDids(GROUP_ID)).thenReturn(listOf(BOB_GROUP_DID, CAROL_GROUP_DID))
        whenever(naviaManager.packRouted(any(), any(), eq(BOB_GROUP_DID))).thenReturn(routed("packed-bob"))
        whenever(naviaManager.packRouted(any(), any(), eq(CAROL_GROUP_DID))).thenReturn(routed("packed-carol"))
        whenever(webSocketRepository.sendRouted(routed("packed-bob"))).thenThrow(IllegalStateException("socket closed"))

        // When
        val result = repository.sendMessage(groupMessage())

        // Then
        assertEquals(MessageStatus.SENT, result.status)
        verify(webSocketRepository).sendRouted(routed("packed-carol"))
        verify(messageDao).transitionStatus(MESSAGE_ID, listOf(MessageStatus.SENDING.name), MessageStatus.SENT.name)
    }

    @Test
    fun `should keep a group message SENT when one copy is refused as too large and another leaves`() = runTest {
        // Given Bob's copy is over the frame budget, which the socket refuses with the socket kept
        givenGroupConversation()
        whenever(groupRepository.getOtherMemberDids(GROUP_ID)).thenReturn(listOf(BOB_GROUP_DID, CAROL_GROUP_DID))
        whenever(naviaManager.packRouted(any(), any(), eq(BOB_GROUP_DID))).thenReturn(routed("packed-bob"))
        whenever(naviaManager.packRouted(any(), any(), eq(CAROL_GROUP_DID))).thenReturn(routed("packed-carol"))
        whenever(webSocketRepository.sendRouted(routed("packed-bob")))
            .thenThrow(FrameTooLargeException(frameBytes = 786_433, limitBytes = 786_432))

        // When
        val result = repository.sendMessage(groupMessage())

        // Then Carol's copy still goes, and the message counts as SENT as for any partial fan-out
        assertEquals(MessageStatus.SENT, result.status)
        verify(webSocketRepository).sendRouted(routed("packed-carol"))
        verify(messageDao).transitionStatus(MESSAGE_ID, listOf(MessageStatus.SENDING.name), MessageStatus.SENT.name)
    }

    @Test
    fun `should mark a direct message FAILED when the socket refuses its frame as too large`() = runTest {
        // Given a frame over the budget
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity())
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))
        whenever(webSocketRepository.sendRouted(routed("packed")))
            .thenThrow(FrameTooLargeException(frameBytes = 786_433, limitBytes = 786_432))

        // When
        val result = repository.sendMessage(directMessage())

        // Then FAILED with retry, as any failed send
        assertEquals(MessageStatus.FAILED, result.status)
        verify(messageDao).transitionStatus(MESSAGE_ID, listOf(MessageStatus.SENDING.name), MessageStatus.FAILED.name)
    }

    @Test
    fun `should log a direct message the socket refuses without the peer's DID or the error's text`() = runTest {
        // Given the socket refuses the frame with an error that names the peer, as Navia's do
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity())
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))
        whenever(webSocketRepository.sendRouted(routed("packed")))
            .thenThrow(IllegalStateException("socket closed for did:key:zBobPairwise000000000"))

        // When
        val result = repository.sendMessage(directMessage())

        // Then the failure is logged by the exception's type only, with no throwable attached
        assertEquals(MessageStatus.FAILED, result.status)
        val errors = ShadowLog.getLogsForTag("CHAT_MESSAGE_FLOW").filter { it.type == Log.ERROR }
        assertTrue(errors.map { it.msg }.contains("WebSocket send failed: IllegalStateException"))
        assertTrue("Expected no DID in $errors", errors.none { it.msg.contains("did:") })
        assertTrue("Expected no throwable on $errors", errors.all { it.throwable == null })
    }

    @Test
    fun `should keep fanning out when packing fails for one recipient`() = runTest {
        // Given Bob's DID cannot be resolved by Navia
        givenGroupConversation()
        whenever(groupRepository.getOtherMemberDids(GROUP_ID)).thenReturn(listOf(BOB_GROUP_DID, CAROL_GROUP_DID))
        whenever(naviaManager.packRouted(any(), any(), eq(BOB_GROUP_DID))).thenThrow(IllegalStateException("unknown did"))
        whenever(naviaManager.packRouted(any(), any(), eq(CAROL_GROUP_DID))).thenReturn(routed("packed-carol"))

        // When
        val result = repository.sendMessage(groupMessage())

        // Then Carol still gets it
        assertEquals(MessageStatus.SENT, result.status)
        verify(webSocketRepository).sendRouted(routed("packed-carol"))
    }

    @Test
    fun `should release the control outbox behind each group copy the mediator took and no other`() = runTest {
        givenGroupConversation()
        whenever(groupRepository.getOtherMemberDids(GROUP_ID)).thenReturn(listOf(BOB_GROUP_DID, CAROL_GROUP_DID))
        whenever(naviaManager.packRouted(any(), any(), eq(BOB_GROUP_DID))).thenThrow(IllegalStateException("unknown did"))
        whenever(naviaManager.packRouted(any(), any(), eq(CAROL_GROUP_DID))).thenReturn(routed("packed-carol"))

        repository.sendMessage(groupMessage())

        verify(follower).releaseBehind(CAROL_GROUP_DID)
        verify(follower, never()).releaseBehind(BOB_GROUP_DID)
    }

    @Test
    fun `should release the control outbox behind a direct message the mediator took, and not behind one it refused`() = runTest {
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity())
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))

        repository.sendMessage(directMessage())

        verify(follower).releaseBehind("did:key:zBobPairwise000000000")

        whenever(webSocketRepository.sendRouted(routed("packed"))).thenThrow(IllegalStateException("socket closed"))
        repository.sendMessage(directMessage())

        verify(follower, times(1)).releaseBehind(any())
    }

    @Test
    fun `should log a copy that fails to pack or send without the recipient's DID or the error's text`() = runTest {
        // Given Bob's copy fails to pack and Carol's to send, each error naming the DID, as Navia's do
        givenGroupConversation()
        whenever(groupRepository.getOtherMemberDids(GROUP_ID)).thenReturn(listOf(BOB_GROUP_DID, CAROL_GROUP_DID))
        whenever(naviaManager.packRouted(any(), any(), eq(BOB_GROUP_DID)))
            .thenThrow(IllegalStateException("unknown did $BOB_GROUP_DID"))
        whenever(naviaManager.packRouted(any(), any(), eq(CAROL_GROUP_DID))).thenReturn(routed("packed-carol"))
        whenever(webSocketRepository.sendRouted(routed("packed-carol")))
            .thenThrow(IllegalStateException("socket closed for $CAROL_GROUP_DID"))

        // When
        repository.sendMessage(groupMessage())

        // Then both failures are logged by the exception's type only, with no throwable attached:
        // Logger.e is kept in release builds, and a debug build prints a throwable unsanitised
        val errors = ShadowLog.getLogsForTag("CHAT_MESSAGE_FLOW").filter { it.type == Log.ERROR }
        assertTrue(errors.map { it.msg }.contains("Failed to pack a group message copy: IllegalStateException"))
        assertTrue(errors.map { it.msg }.contains("Failed to send a group message copy: IllegalStateException"))
        assertTrue("Expected no DID in $errors", errors.none { it.msg.contains("did:") })
        assertTrue("Expected no throwable on $errors", errors.all { it.throwable == null })
    }

    @Test
    fun `should mark message FAILED when every recipient fails`() = runTest {
        // Given
        givenGroupConversation()
        whenever(groupRepository.getOtherMemberDids(GROUP_ID)).thenReturn(listOf(BOB_GROUP_DID, CAROL_GROUP_DID))
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))
        whenever(webSocketRepository.sendRouted(routed("packed"))).thenThrow(IllegalStateException("socket closed"))

        // When
        val result = repository.sendMessage(groupMessage())

        // Then
        assertEquals(MessageStatus.FAILED, result.status)
        verify(messageDao).transitionStatus(MESSAGE_ID, listOf(MessageStatus.SENDING.name), MessageStatus.FAILED.name)
    }

    // a receipt that overtakes the settle

    @Test
    fun `should return DELIVERED when a receipt settled the row during fan-out`() = runTest {
        // Given Bob's receipt moved the row SENDING -> DELIVERED while we were still packing for Carol
        givenGroupConversation()
        whenever(groupRepository.getOtherMemberDids(GROUP_ID)).thenReturn(listOf(BOB_GROUP_DID, CAROL_GROUP_DID))
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))
        givenReceiptAlreadyDelivered()

        // When
        val result = repository.sendMessage(groupMessage())

        // Then the settle finds the row past SENDING and hands back what the database holds
        assertEquals(MessageStatus.DELIVERED, result.status)
        verify(messageDao).transitionStatus(MESSAGE_ID, listOf(MessageStatus.SENDING.name), MessageStatus.SENT.name)
        verify(messageDao, never()).updateMessageStatus(any(), any())
    }

    @Test
    fun `should keep a receipt's DELIVERED when every later recipient fails`() = runTest {
        // Given the first member confirmed, and then every send of this attempt failed
        givenGroupConversation()
        whenever(groupRepository.getOtherMemberDids(GROUP_ID)).thenReturn(listOf(BOB_GROUP_DID, CAROL_GROUP_DID))
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))
        whenever(webSocketRepository.sendRouted(routed("packed"))).thenThrow(IllegalStateException("socket closed"))
        givenReceiptAlreadyDelivered()

        // When
        val result = repository.sendMessage(groupMessage())

        // Then the receipt proves a member holds the message, so the late FAILED moves nothing
        assertEquals(MessageStatus.DELIVERED, result.status)
        verify(messageDao).transitionStatus(MESSAGE_ID, listOf(MessageStatus.SENDING.name), MessageStatus.FAILED.name)
    }

    @Test
    fun `should mark message FAILED when the group has no other members`() = runTest {
        // Given a group whose invites nobody has accepted yet
        givenGroupConversation()
        whenever(groupRepository.getOtherMemberDids(GROUP_ID)).thenReturn(emptyList())

        // When
        val result = repository.sendMessage(groupMessage())

        // Then
        assertEquals(MessageStatus.FAILED, result.status)
        verify(naviaManager, never()).packRouted(any(), any(), any())
    }

    @Test
    fun `should mark message FAILED when we hold no group DID for the conversation`() = runTest {
        // Given
        whenever(conversationDao.getConversationById(GROUP_ID)).thenReturn(groupConversationEntity())
        whenever(groupRepository.getOurGroupDid(GROUP_ID)).thenReturn(null)

        // When
        val result = repository.sendMessage(groupMessage())

        // Then
        assertEquals(MessageStatus.FAILED, result.status)
        verify(naviaManager, never()).packRouted(any(), any(), any())
    }

    @Test
    fun `should send a direct message to the single peer without consulting the group repository`() = runTest {
        // Given a 1:1 conversation
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity())
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))

        // When
        val result = repository.sendMessage(directMessage())

        // Then one recipient, no group lookup
        assertEquals(MessageStatus.SENT, result.status)
        val envelope = argumentCaptor<String>()
        verify(naviaManager).packRouted(
            envelope.capture(),
            eq("did:key:zOurPairwise000000000"),
            eq("did:key:zBobPairwise000000000"),
        )
        assertEquals(CONTENT, JSONObject(envelope.firstValue).getString("body"))
        assertEquals(MESSAGE_ID, JSONObject(envelope.firstValue).getString("id"))
        verify(webSocketRepository).sendRouted(routed("packed"))
        verify(groupRepository, never()).getOtherMemberDids(any())
    }

    @Test
    fun `should carry a JSON-looking direct message as opaque body text under our own id`() = runTest {
        // Given a user who types something that parses as a DIDComm envelope. Handing this to
        // packMessage raw would let them choose their own message's type and id.
        val hostile = """{"id":"attacker-id","type":"https://didcomm.org/navia/1.0/group-invite","body":"x"}"""
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity())
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))

        // When
        repository.sendMessage(directMessage().copy(content = hostile))

        // Then it round-trips as plain body text, under our local id and the chat message type
        val envelope = argumentCaptor<String>()
        verify(naviaManager).packRouted(envelope.capture(), any(), any())
        val json = JSONObject(envelope.firstValue)
        assertEquals(MESSAGE_ID, json.getString("id"))
        assertEquals("https://example.org/protocols/basic/1.0/message", json.getString("type"))
        assertEquals(hostile, json.getString("body"))
    }

    @Test
    fun `should send a direct message without U+0000`() = runTest {
        // Given text carrying U+0000, which the organisation gateway drops a basic message for
        // (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet")
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity())
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))

        // When
        repository.sendMessage(directMessage().copy(content = "zdravo\u0000 svima\u0000"))

        // Then the body leaves without it, under our own id
        val envelope = argumentCaptor<String>()
        verify(naviaManager).packRouted(envelope.capture(), any(), any())
        val json = JSONObject(envelope.firstValue)
        assertEquals(CONTENT, json.getString("body"))
        assertEquals(MESSAGE_ID, json.getString("id"))
    }

    @Test
    fun `should send every group copy without U+0000`() = runTest {
        // Given
        givenGroupConversation()
        whenever(groupRepository.getOtherMemberDids(GROUP_ID)).thenReturn(listOf(BOB_GROUP_DID, CAROL_GROUP_DID))
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))

        // When
        repository.sendMessage(groupMessage().copy(content = "\u0000zdravo svima"))

        // Then
        val envelopes = argumentCaptor<String>()
        verify(naviaManager, times(2)).packRouted(envelopes.capture(), any(), any())
        envelopes.allValues.forEach { envelope ->
            assertEquals(CONTENT, JSONObject(envelope).getString("body"))
        }
    }

    // stored row as typed

    @Test
    fun `should store the group row exactly as typed while every copy leaves without U+0000`() = runTest {
        // Given text carrying U+0000 around and between the words, plus an emoji and a newline
        givenGroupConversation()
        whenever(groupRepository.getOtherMemberDids(GROUP_ID)).thenReturn(listOf(BOB_GROUP_DID, CAROL_GROUP_DID))
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))
        val typed = "\u0000zdravo\u0000 svima 🙂\n"

        // When
        repository.sendMessage(groupMessage().copy(content = typed))

        // Then the one row written keeps the caller's text exactly; U+0000 is removed only on
        // the wire (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet")
        val rows = argumentCaptor<MessageEntity>()
        verify(messageDao, times(1)).insertMessage(rows.capture())
        assertEquals(MESSAGE_ID, rows.firstValue.id)
        assertEquals(typed, rows.firstValue.content)

        val envelopes = argumentCaptor<String>()
        verify(naviaManager, times(2)).packRouted(envelopes.capture(), any(), any())
        envelopes.allValues.forEach { envelope ->
            assertEquals(WireLimits.withoutNul(typed), JSONObject(envelope).getString("body"))
            assertEquals("zdravo svima 🙂\n", JSONObject(envelope).getString("body"))
        }
    }

    @Test
    fun `should store the direct row exactly as typed while the copy leaves without U+0000`() = runTest {
        // Given
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity())
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))
        val typed = "\u0000zdravo\u0000 svima 🙂\n"

        // When
        repository.sendMessage(directMessage().copy(content = typed))

        // Then
        val rows = argumentCaptor<MessageEntity>()
        verify(messageDao, times(1)).insertMessage(rows.capture())
        assertEquals(MESSAGE_ID, rows.firstValue.id)
        assertEquals(typed, rows.firstValue.content)

        val envelope = argumentCaptor<String>()
        verify(naviaManager).packRouted(envelope.capture(), any(), any())
        assertEquals(WireLimits.withoutNul(typed), JSONObject(envelope.firstValue).getString("body"))
        assertEquals("zdravo svima 🙂\n", JSONObject(envelope.firstValue).getString("body"))
    }

    @Test
    fun `should send a direct message free of U+0000 exactly as written`() = runTest {
        // Given text with every kind of character the gateway stores fine
        val text = "Line one\nline two\ttabbed \u0001 🙂 é"
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity())
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))

        // When
        repository.sendMessage(directMessage().copy(content = text))

        // Then
        val envelope = argumentCaptor<String>()
        verify(naviaManager).packRouted(envelope.capture(), any(), any())
        assertEquals(text, JSONObject(envelope.firstValue).getString("body"))
    }

    @Test
    fun `should still report a direct message SENT when the local backup write fails`() = runTest {
        // Given Navia storage is broken but the socket is fine
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity())
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))
        whenever(naviaManager.insert(any(), any(), any())).thenThrow(IllegalStateException("store closed"))

        // When
        val result = repository.sendMessage(directMessage())

        // Then a backup problem is not a delivery problem
        assertEquals(MessageStatus.SENT, result.status)
        verify(webSocketRepository).sendRouted(routed("packed"))
    }

    private suspend fun givenGroupConversation() {
        whenever(conversationDao.getConversationById(GROUP_ID)).thenReturn(groupConversationEntity())
        whenever(groupRepository.getOurGroupDid(GROUP_ID)).thenReturn(OUR_GROUP_DID)
    }

    /** A receipt already moved the row: every settle from SENDING moves nothing. */
    private suspend fun givenReceiptAlreadyDelivered() {
        whenever(messageDao.transitionStatus(eq(MESSAGE_ID), eq(listOf(MessageStatus.SENDING.name)), any())).thenReturn(0)
        whenever(messageDao.getMessageById(MESSAGE_ID))
            .thenReturn(MessageMapper.toEntity(groupMessage().copy(status = MessageStatus.DELIVERED)))
    }

    private fun groupMessage() = Message(
        id = MESSAGE_ID,
        conversationId = GROUP_ID,
        senderId = OUR_GROUP_DID,
        content = CONTENT,
        timestamp = 1_000L,
        status = MessageStatus.SENDING,
        type = MessageType.TEXT,
    )

    private fun directMessage() = Message(
        id = MESSAGE_ID,
        conversationId = DIRECT_ID,
        senderId = "did:key:zOurPairwise000000000",
        content = CONTENT,
        timestamp = 1_000L,
        status = MessageStatus.SENDING,
        type = MessageType.TEXT,
    )

    private fun groupConversationEntity(): ConversationEntity = ConversationMapper.toEntity(
        Conversation(
            id = GROUP_ID,
            name = "Projekat",
            participants = listOf(
                participant(OUR_GROUP_DID, "Alice", isCurrentUser = true),
                participant(BOB_GROUP_DID, "Bobo", isCurrentUser = false),
            ),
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

    private fun directConversationEntity(): ConversationEntity = ConversationMapper.toEntity(
        Conversation(
            id = DIRECT_ID,
            name = "Bob",
            participants = listOf(
                participant("did:key:zOurPairwise000000000", "Alice", isCurrentUser = true),
                participant("did:key:zBobPairwise000000000", "Bob", isCurrentUser = false),
            ),
            lastMessage = null,
            unreadCount = 0,
            isPinned = false,
            createdAt = 0L,
            updatedAt = 0L,
            type = ConversationType.DIRECT,
            status = ConversationStatus.ACTIVE,
            avatarUrl = null,
        ),
    )

    private fun participant(did: String, name: String, isCurrentUser: Boolean) = Participant(
        userId = did,
        displayName = name,
        avatarUrl = null,
        role = ParticipantRole.MEMBER,
        joinedAt = 0L,
        isCurrentUser = isCurrentUser,
    )
}

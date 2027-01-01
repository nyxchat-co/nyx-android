package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.attachments.transfer.AttachmentPayload
import com.nyx.nyxchat.data.attachments.transfer.NoOutgoingAttachments
import com.nyx.nyxchat.data.attachments.transfer.OutgoingAttachments
import com.nyx.nyxchat.data.attachments.transfer.StaleAttachments
import com.nyx.nyxchat.data.devices.Introductions
import com.nyx.nyxchat.data.local.database.dao.ContactDao
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.GroupInviteDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.database.entity.MessageRecipientStatus
import com.nyx.nyxchat.data.local.database.entity.MessageWithAttachments
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.navia.NaviaManager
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
import com.nyx.nyxchat.domain.websocket.model.UpdateRequired
import com.nyx.nyxchat.domain.whistle.MailboxHold
import com.nyx.nyxchat.routed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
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
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Unit tests for the outbox half of [MessageRepositoryImpl].
 *
 * A resend has to be indistinguishable from the original send on the wire — same id, same
 * envelope — because the recipient files messages by id. A resend that picked a new id would land
 * as a second copy of a message the peer may already have.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class MessageRepositoryImplOutboxTest {

    private companion object {
        const val DIRECT_ID = "direct-conversation-1"
        const val GROUP_ID = "group-conversation-1"
        const val MESSAGE_ID = "message-uuid-1"
        const val OUR_DID = "did:key:zOurPairwise000000000"
        const val BOB_DID = "did:key:zBobPairwise000000000"
        const val CONTENT = "zdravo"
        const val SENT_AT = 1_000L
    }

    private val messageDao: MessageDao = mock()
    private val conversationDao: ConversationDao = mock()
    private val groupMemberDao: GroupMemberDao = mock()
    private val groupInviteDao: GroupInviteDao = mock()
    private val contactDao: ContactDao = mock()
    private val naviaManager: NaviaManager = mock()
    private val wire = com.nyx.nyxchat.data.whistle.FakeWhistleWire()
    private val webSocketRepository: WebSocketRepository = mock()
    private val groupRepository: GroupRepository = mock {
        // Every member a test lists was in the group when its messages were written
        onBlocking { getMembersJoinedAfter(any(), any()) } doReturn emptyList()
    }

    private val transaction = object : DatabaseTransactionRunner {
        override suspend fun <R> invoke(block: suspend () -> R): R = block()
    }

    private lateinit var repository: MessageRepositoryImpl

    @Before
    fun setup() {
        whenever(webSocketRepository.isConnected).thenReturn(MutableStateFlow(true))
        runBlocking { whenever(webSocketRepository.hasMailboxRoute(anyOrNull())).thenReturn(false) }
        whenever(webSocketRepository.updateRequired).thenReturn(MutableStateFlow(null))
        // Every settle is a compare-and-set. A bare mock reports that each one lost a race, and
        // givenStoredFailedMessage's FAILED row would then read back as the result.
        kotlinx.coroutines.runBlocking {
            whenever(messageDao.transitionStatus(any(), any(), any())).thenReturn(1)
            // An authenticated socket: the send paths' bounded wait for one returns at once.
            whenever(webSocketRepository.awaitConnected(any())).thenReturn(true)
            // An empty outbox: a send that meets a down socket finds no older failed message to
            // queue behind (the ordering cases live in MessageRepositoryImplSendOrderTest).
            whenever(messageDao.getFailedMessages()).thenReturn(emptyList())
            messageDao.stubEmptyRecipientRows()
        }
        repository = repositoryWith(NoOutgoingAttachments)
    }

    private fun repositoryWith(attachments: OutgoingAttachments, mailboxes: MailboxHold = MailboxHold.None, introductions: Introductions? = null) = MessageRepositoryImpl(
        introductions = introductions?.let { dagger.Lazy { it } },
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
        outgoingAttachments = attachments,
        whistleWire = wire,
        mailboxes = mailboxes,
    )

    @Test
    fun `should replay a failed message under its original id and settle it SENT`() = runTest {
        // Given
        givenStoredFailedMessage()
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))

        // When
        val result = repository.resendMessage(MESSAGE_ID)

        // Then - same id, same body, same recipient as the original attempt
        assertEquals(MessageStatus.SENT, result?.status)
        assertEquals(MESSAGE_ID, result?.id)
        val envelope = argumentCaptor<String>()
        verify(naviaManager).packRouted(envelope.capture(), org.mockito.kotlin.eq(OUR_DID), org.mockito.kotlin.eq(BOB_DID))
        val json = JSONObject(envelope.firstValue)
        assertEquals(MESSAGE_ID, json.getString("id"))
        assertEquals(CONTENT, json.getString("body"))
        // A message written before its replay carries its own time, so the receiver files it in the order it was written
        assertEquals(SENT_AT, json.getLong("sent_at"))
        verify(webSocketRepository).sendRouted(routed("packed"))
    }

    @Test
    fun `should replay a stored message that carries U+0000 without it`() = runTest {
        // Given a row written before the app removed U+0000 from outgoing text
        // (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet")
        whenever(messageDao.getMessageById(MESSAGE_ID)).thenReturn(failedEntity().copy(content = "zdr\u0000avo\u0000"))
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity())
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))

        // When
        repository.resendMessage(MESSAGE_ID)

        // Then the replay goes out clean, under the original id
        val envelope = argumentCaptor<String>()
        verify(naviaManager).packRouted(envelope.capture(), any(), any())
        val json = JSONObject(envelope.firstValue)
        assertEquals(MESSAGE_ID, json.getString("id"))
        assertEquals(CONTENT, json.getString("body"))
    }

    @Test
    fun `should replay a failed reply with its quote in an object body under the original id`() = runTest {
        // Given a stored reply, whose quote lives in reply_quote
        val quote = com.nyx.nyxchat.domain.model.ReplyTo(id = "orig-1", senderId = BOB_DID, kind = com.nyx.nyxchat.domain.model.ReplyKind.IMAGE, text = "beach")
        whenever(messageDao.getMessageById(MESSAGE_ID)).thenReturn(
            failedEntity().copy(
                replyToMessageId = quote.id,
                replyQuote = com.nyx.nyxchat.domain.model.ReplyToCodec.encode(quote),
            ),
        )
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity())
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))

        // When
        repository.resendMessage(MESSAGE_ID)

        // Then the body is the reply object, and the envelope keeps the original id and type
        val envelope = argumentCaptor<String>()
        verify(naviaManager).packRouted(envelope.capture(), any(), any())
        val json = JSONObject(envelope.firstValue)
        assertEquals(MESSAGE_ID, json.getString("id"))
        val body = json.getJSONObject("body")
        assertEquals(CONTENT, body.getString("text"))
        val sent = body.getJSONObject("reply_to")
        assertEquals("orig-1", sent.getString("id"))
        assertEquals(BOB_DID, sent.getString("from"))
        assertEquals("image", sent.getString("kind"))
        assertEquals("beach", sent.getString("text"))
    }

    @Test
    fun `should replay a failed message with its link preview in an object body`() = runTest {
        val url = "https://example.org/a"
        val preview = com.nyx.nyxchat.domain.model.LinkPreview(url, "Example", "A page", byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 1))
        whenever(messageDao.getMessageById(MESSAGE_ID)).thenReturn(
            failedEntity().copy(
                content = "see $url",
                linkPreview = com.nyx.nyxchat.domain.model.LinkPreviewCodec.encodeStored(preview),
            ),
        )
        whenever(messageDao.thumbOf(MESSAGE_ID)).thenReturn(preview.thumb)
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity())
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))

        repository.resendMessage(MESSAGE_ID)

        val envelope = argumentCaptor<String>()
        verify(naviaManager).packRouted(envelope.capture(), any(), any())
        val body = JSONObject(envelope.firstValue).getJSONObject("body")
        assertEquals("see $url", body.getString("text"))
        assertEquals(false, body.has("reply_to"))
        val sent = body.getJSONObject("link_preview")
        assertEquals(url, sent.getString("url"))
        assertEquals("Example", sent.getString("title"))
        assertEquals("A page", sent.getString("description"))
        assertEquals(true, sent.has("thumb"))
    }

    @Test
    fun `should drop the preview and keep the text when the whole body is over budget`() = runTest {
        val url = "https://example.org/a"
        val thumb = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()) + ByteArray(32_000)
        val preview = com.nyx.nyxchat.domain.model.LinkPreview(url, "Example", thumb = thumb)
        val text = "$url " + "x".repeat(com.nyx.nyxchat.domain.model.MessageText.MAX_CHAT_TEXT_BYTES - url.length - 1 - 100)
        whenever(messageDao.getMessageById(MESSAGE_ID)).thenReturn(
            failedEntity().copy(
                content = text,
                linkPreview = com.nyx.nyxchat.domain.model.LinkPreviewCodec.encodeStored(preview),
            ),
        )
        whenever(messageDao.thumbOf(MESSAGE_ID)).thenReturn(thumb)
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity())
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))

        repository.resendMessage(MESSAGE_ID)

        val envelope = argumentCaptor<String>()
        verify(naviaManager).packRouted(envelope.capture(), any(), any())
        // With the preview gone and no quote, the body is the plain string it always was
        assertEquals(text, JSONObject(envelope.firstValue).getString("body"))
    }

    @Test
    fun `should keep the frame of a plain message byte identical`() = runTest {
        givenStoredFailedMessage()
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))

        repository.resendMessage(MESSAGE_ID)

        val envelope = argumentCaptor<String>()
        verify(naviaManager).packRouted(envelope.capture(), any(), any())
        // The exact text a string body has always produced, built the way the repository built it before replies,
        // and the time it was written, which a replay carries
        val unchanged = JSONObject().apply {
            put("id", MESSAGE_ID)
            put("type", "https://example.org/protocols/basic/1.0/message")
            put("body", CONTENT)
            put("sent_at", SENT_AT)
        }.toString()
        assertEquals(unchanged, envelope.firstValue)
    }

    @Test
    fun `should carry the chat timer in the body once the chat has had one`() = runTest {
        whenever(messageDao.getMessageById(MESSAGE_ID)).thenReturn(failedEntity())
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity().copy(disappearSecs = 3_600, disappearRev = 2))
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))

        repository.resendMessage(MESSAGE_ID)

        val envelope = argumentCaptor<String>()
        verify(naviaManager).packRouted(envelope.capture(), any(), any())
        val body = JSONObject(envelope.firstValue).getJSONObject("body")
        assertEquals(CONTENT, body.getString("text"))
        assertEquals(3_600, body.getJSONObject("timer").getInt("secs"))
        assertEquals(2L, body.getJSONObject("timer").getLong("rev"))
    }

    @Test
    fun `should carry a timer that is off, so the peer learns the chat turned it off`() = runTest {
        whenever(messageDao.getMessageById(MESSAGE_ID)).thenReturn(failedEntity())
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity().copy(disappearSecs = 0, disappearRev = 3))
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))

        repository.resendMessage(MESSAGE_ID)

        val envelope = argumentCaptor<String>()
        verify(naviaManager).packRouted(envelope.capture(), any(), any())
        assertEquals(0, JSONObject(envelope.firstValue).getJSONObject("body").getJSONObject("timer").getInt("secs"))
    }

    @Test
    fun `should stamp the row with the lifetime of the timer a retry carries`() = runTest {
        // The row was stored under another setting: the retry goes out with the chat's setting of now
        whenever(messageDao.getMessageById(MESSAGE_ID)).thenReturn(failedEntity().copy(ttlSecs = 300))
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity().copy(disappearSecs = 3_600, disappearRev = 2))
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))

        repository.resendMessage(MESSAGE_ID)

        verify(messageDao).stampLifetime(MESSAGE_ID, 3_600)
    }

    @Test
    fun `should stamp the row with no lifetime when the retry carries a timer that is off`() = runTest {
        whenever(messageDao.getMessageById(MESSAGE_ID)).thenReturn(failedEntity().copy(ttlSecs = 300))
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity().copy(disappearSecs = 0, disappearRev = 3))
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))

        repository.resendMessage(MESSAGE_ID)

        verify(messageDao).stampLifetime(MESSAGE_ID, null)
        val envelope = argumentCaptor<String>()
        verify(naviaManager).packRouted(envelope.capture(), any(), any())
        assertEquals(0, JSONObject(envelope.firstValue).getJSONObject("body").getJSONObject("timer").getInt("secs"))
    }

    @Test
    fun `should not carry a timer for a whistle thread whatever its row holds`() = runTest {
        whenever(messageDao.getMessageById(MESSAGE_ID)).thenReturn(failedEntity())
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(
            directConversationEntity().copy(type = ConversationType.WHISTLE.name, disappearSecs = 3_600, disappearRev = 2),
        )

        repository.resendMessage(MESSAGE_ID)

        assertEquals(CONTENT, JSONObject(wire.sent.single().envelope).getString("body"))
    }

    /**
     * A SENT row that went out under [ttlSecs], as Room holds it: with a clock that runs when it has
     * one, and with none when it has none. The stamp finds none to write either way.
     */
    private suspend fun givenRunningClock(ttlSecs: Int?, disappearSecs: Int, disappearRev: Long) {
        val running = failedEntity().copy(status = MessageStatus.SENT.name, ttlSecs = ttlSecs, expiresAt = ttlSecs?.let { 9_000L })
        val conversation = directConversationEntity().copy(disappearSecs = disappearSecs, disappearRev = disappearRev)
        whenever(messageDao.getMessageById(MESSAGE_ID)).thenReturn(running)
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(conversation)
        whenever(conversationDao.findAnyConversationCandidates(BOB_DID)).thenReturn(listOf(conversation))
        whenever(messageDao.getOwnMessagesSince(any(), any(), any(), any(), any(), any(), any())).thenReturn(listOf(running))
        whenever(messageDao.getRecipientRowsSince(any(), any(), any(), any(), any(), any())).thenReturn(emptyList())
        whenever(messageDao.stampLifetime(any(), anyOrNull())).thenReturn(0)
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))
    }

    private suspend fun packedBody(): JSONObject {
        val envelope = argumentCaptor<String>()
        verify(naviaManager).packRouted(envelope.capture(), any(), any())
        return JSONObject(envelope.firstValue).getJSONObject("body")
    }

    @Test
    fun `should send an older message under the lifetime its clock runs on, not the chat's now`() = runTest {
        givenRunningClock(ttlSecs = 300, disappearSecs = 3_600, disappearRev = 3)

        repository.resendUndelivered(OUR_DID, BOB_DID, haveUntil = null)

        val timer = packedBody().getJSONObject("timer")
        assertEquals(300, timer.getInt("secs"))
        assertEquals(2L, timer.getLong("rev"))
    }

    @Test
    fun `should send an older message with no lifetime as off, below the setting`() = runTest {
        givenRunningClock(ttlSecs = null, disappearSecs = 3_600, disappearRev = 2)

        repository.resendUndelivered(OUR_DID, BOB_DID, haveUntil = null)

        val timer = packedBody().getJSONObject("timer")
        assertEquals(0, timer.getInt("secs"))
        assertEquals(1L, timer.getLong("rev"))
    }

    @Test
    fun `should send an older message that no revision can sit below with no timer`() = runTest {
        givenRunningClock(ttlSecs = 300, disappearSecs = 3_600, disappearRev = 1)

        repository.resendUndelivered(OUR_DID, BOB_DID, haveUntil = null)

        val envelope = argumentCaptor<String>()
        verify(naviaManager).packRouted(envelope.capture(), any(), any())
        // The plain string body a chat that never had a timer has always sent
        assertEquals(CONTENT, JSONObject(envelope.firstValue).getString("body"))
    }

    @Test
    fun `should carry the chat's own timer on an older message whose lifetime is the setting`() = runTest {
        givenRunningClock(ttlSecs = 3_600, disappearSecs = 3_600, disappearRev = 3)

        repository.resendUndelivered(OUR_DID, BOB_DID, haveUntil = null)

        val timer = packedBody().getJSONObject("timer")
        assertEquals(3_600, timer.getInt("secs"))
        assertEquals(3L, timer.getLong("rev"))
    }

    @Test
    fun `should carry the chat's off timer on an older message that runs no clock while the chat is off`() = runTest {
        givenRunningClock(ttlSecs = null, disappearSecs = 0, disappearRev = 3)

        repository.resendUndelivered(OUR_DID, BOB_DID, haveUntil = null)

        val timer = packedBody().getJSONObject("timer")
        assertEquals(0, timer.getInt("secs"))
        assertEquals(3L, timer.getLong("rev"))
    }

    @Test
    fun `should claim a replayed message from FAILED into SENDING on its way out`() = runTest {
        // Given
        givenStoredFailedMessage()
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))

        // When
        repository.resendMessage(MESSAGE_ID)

        // Then - the bubble shows the attempt while it is in flight, and every status write on the
        // way is a compare-and-set
        val order = inOrder(messageDao)
        order.verify(messageDao).transitionStatus(MESSAGE_ID, listOf(MessageStatus.FAILED.name), MessageStatus.SENDING.name)
        order.verify(messageDao).transitionStatus(MESSAGE_ID, listOf(MessageStatus.SENDING.name), MessageStatus.SENT.name)
        verify(messageDao, never()).updateMessageStatus(any(), any())
    }

    @Test
    fun `should settle a resend cancelled while it claims the row`() = runTest {
        // Given - Room commits the claim and the coroutine resumes cancelled, as it does when the
        // chat closes at that instant
        givenStoredFailedMessage()
        whenever(
            messageDao.transitionStatus(MESSAGE_ID, listOf(MessageStatus.FAILED.name), MessageStatus.SENDING.name),
        ).thenThrow(CancellationException("chat closed"))

        // When
        assertThrows(CancellationException::class.java) {
            kotlinx.coroutines.runBlocking { repository.resendMessage(MESSAGE_ID) }
        }

        // Then - the row is settled on the way out and nothing reaches the wire
        verify(messageDao).transitionStatus(MESSAGE_ID, listOf(MessageStatus.SENDING.name), MessageStatus.FAILED.name)
        verify(naviaManager, never()).packRouted(any(), any(), any())
    }

    @Test
    fun `should leave a replayed message FAILED when the socket is down`() = runTest {
        // Given a socket that is still down when the bounded wait for it runs out
        givenStoredFailedMessage()
        whenever(webSocketRepository.isConnected).thenReturn(MutableStateFlow(false))
        runBlocking { whenever(webSocketRepository.hasMailboxRoute(anyOrNull())).thenReturn(false) }
        whenever(webSocketRepository.awaitConnected(any())).thenReturn(false)
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))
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
            whistleWire = wire,
        )

        // When
        val result = repository.resendMessage(MESSAGE_ID)

        // Then
        assertEquals(MessageStatus.FAILED, result?.status)
        verify(messageDao).transitionStatus(MESSAGE_ID, listOf(MessageStatus.SENDING.name), MessageStatus.FAILED.name)
        verify(naviaManager, never()).packRouted(any(), any(), any())
        verify(webSocketRepository, never()).sendRouted(any())
    }

    // disappearing messages

    @Test
    fun `should store a sent message with the lifetime of its chat`() = runTest {
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity().copy(disappearSecs = 3_600, disappearRev = 1))
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))

        repository.sendMessage(outgoingMessage())

        val stored = argumentCaptor<com.nyx.nyxchat.data.local.database.entity.MessageEntity>()
        verify(messageDao).insertMessage(stored.capture())
        assertEquals(3_600, stored.firstValue.ttlSecs)
        assertEquals("its clock starts when the mediator takes it", null, stored.firstValue.expiresAt)
    }

    @Test
    fun `should give a message sent while the timer is off no lifetime`() = runTest {
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity().copy(disappearSecs = 0, disappearRev = 4))
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))

        repository.sendMessage(outgoingMessage())

        val stored = argumentCaptor<com.nyx.nyxchat.data.local.database.entity.MessageEntity>()
        verify(messageDao).insertMessage(stored.capture())
        assertEquals(null, stored.firstValue.ttlSecs)
    }

    @Test
    fun `should give a message in a whistle thread no lifetime`() = runTest {
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(
            directConversationEntity().copy(type = ConversationType.WHISTLE.name, disappearSecs = 3_600, disappearRev = 1),
        )
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))

        repository.sendMessage(outgoingMessage())

        val stored = argumentCaptor<com.nyx.nyxchat.data.local.database.entity.MessageEntity>()
        verify(messageDao).insertMessage(stored.capture())
        assertEquals(null, stored.firstValue.ttlSecs)
    }

    // a socket that is re-authenticating

    @Test
    fun `should wait for a re-authenticating socket and then send a 1-1 message`() = runTest {
        // Given a direct chat whose socket is between the drop and the ACK of its new AUTH
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity())
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))
        val socketBack = CompletableDeferred<Boolean>()
        whenever(webSocketRepository.awaitConnected(any())).doSuspendableAnswer { socketBack.await() }

        // When the user sends
        val sending = async { repository.sendMessage(outgoingMessage()) }
        runCurrent()

        // Then nothing is packed or settled while the socket comes back: the row stays SENDING
        verify(naviaManager, never()).packRouted(any(), any(), any())
        verify(messageDao, never()).transitionStatus(any(), any(), any())

        // When the socket authenticates
        socketBack.complete(true)

        // Then the message goes out on this same attempt, never passing through FAILED
        assertEquals(MessageStatus.SENT, sending.await().status)
        verify(webSocketRepository).awaitConnected(AppConstants.WebSocket.SEND_WAIT_FOR_AUTH_MS)
        verify(webSocketRepository).sendRouted(routed("packed"))
        verify(messageDao).transitionStatus(MESSAGE_ID, listOf(MessageStatus.SENDING.name), MessageStatus.SENT.name)
        verify(messageDao, never())
            .transitionStatus(MESSAGE_ID, listOf(MessageStatus.SENDING.name), MessageStatus.FAILED.name)
    }

    @Test
    fun `should keep a message written offline SENDING, then replay it from SENDING when a connection authenticates`() = runTest {
        // Given a socket that is still down when the bounded wait runs out
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity())
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))
        whenever(webSocketRepository.isConnected).thenReturn(MutableStateFlow(false))
        runBlocking { whenever(webSocketRepository.hasMailboxRoute(anyOrNull())).thenReturn(false) }
        whenever(webSocketRepository.awaitConnected(any())).thenReturn(false)

        // When
        val result = repository.sendMessage(outgoingMessage())

        // Then the row stays SENDING, the dimmed bubble, and nothing is packed for a socket that
        // cannot carry it
        assertEquals(MessageStatus.SENDING, result.status)
        verify(messageDao, never()).transitionStatus(any(), any(), org.mockito.kotlin.eq(MessageStatus.FAILED.name))
        verify(naviaManager, never()).packRouted(any(), any(), any())
        verify(webSocketRepository, never()).sendRouted(any())

        // When a connection authenticates and the outbox reads what was held
        whenever(webSocketRepository.awaitConnected(any())).thenReturn(true)
        whenever(messageDao.getMessageById(MESSAGE_ID)).thenReturn(failedEntity().copy(status = MessageStatus.SENDING.name))
        assertEquals(listOf(MESSAGE_ID), repository.heldOfflineMessages().map { it.id })

        // Then the row never left SENDING, so the chat never shows it failed
        verify(messageDao, never()).transitionStatus(any(), any(), org.mockito.kotlin.eq(MessageStatus.FAILED.name))

        // When the outbox replays it
        assertEquals(MessageStatus.SENT, repository.resendHeld(MESSAGE_ID)?.status)

        // Then it goes out under its original id, claimed from SENDING by compare-and-set
        verify(messageDao).transitionStatus(MESSAGE_ID, listOf(MessageStatus.SENDING.name, MessageStatus.FAILED.name), MessageStatus.SENDING.name)
        verify(webSocketRepository).sendRouted(routed("packed"))
        verify(messageDao, never()).transitionStatus(any(), any(), org.mockito.kotlin.eq(MessageStatus.FAILED.name))
    }

    @Test
    fun `should leave a held row the user cancelled out of the outbox`() = runTest {
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity())
        whenever(webSocketRepository.isConnected).thenReturn(MutableStateFlow(false))
        runBlocking { whenever(webSocketRepository.hasMailboxRoute(anyOrNull())).thenReturn(false) }
        whenever(webSocketRepository.awaitConnected(any())).thenReturn(false)
        repository.sendMessage(outgoingMessage())

        // The row was cancelled meanwhile: it is gone, or no longer SENDING
        whenever(messageDao.getMessageById(MESSAGE_ID)).thenReturn(null)
        assertEquals(emptyList<String>(), repository.heldOfflineMessages().map { it.id })

        // And it does not come back
        whenever(messageDao.getMessageById(MESSAGE_ID)).thenReturn(failedEntity().copy(status = MessageStatus.SENDING.name))
        assertEquals(emptyList<String>(), repository.heldOfflineMessages().map { it.id })
    }

    @Test
    fun `should not offer a held row another attempt is sending, and drop it once that attempt settled it`() = runTest {
        // Given a held row
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity())
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))
        whenever(webSocketRepository.isConnected).thenReturn(MutableStateFlow(false))
        runBlocking { whenever(webSocketRepository.hasMailboxRoute(anyOrNull())).thenReturn(false) }
        whenever(webSocketRepository.awaitConnected(any())).thenReturn(false)
        repository.sendMessage(outgoingMessage())
        whenever(messageDao.getMessageById(MESSAGE_ID)).thenReturn(failedEntity().copy(status = MessageStatus.SENDING.name))

        // When another attempt takes the row and waits for the socket
        val socketBack = CompletableDeferred<Boolean>()
        whenever(webSocketRepository.awaitConnected(any())).doSuspendableAnswer { socketBack.await() }
        val attempt = async { repository.resendMessage(MESSAGE_ID) }
        runCurrent()

        // Then the outbox leaves it to that attempt
        assertEquals(emptyList<String>(), repository.heldOfflineMessages().map { it.id })

        // When the attempt ends with the row sent, a later read drops the hold
        socketBack.complete(true)
        attempt.await()
        whenever(messageDao.getMessageById(MESSAGE_ID)).thenReturn(failedEntity().copy(status = MessageStatus.SENT.name))
        assertEquals(emptyList<String>(), repository.heldOfflineMessages().map { it.id })
    }

    @Test
    fun `should settle a first send FAILED when the socket came back as its wait ended`() = runTest {
        // Given a socket that authenticated just after the bounded wait gave up: no sweep is coming for a hold
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity())
        whenever(webSocketRepository.awaitConnected(any())).thenReturn(false)

        // When
        val result = repository.sendMessage(outgoingMessage())

        // Then the row goes to the outbox as FAILED, which sweeps it on its own, and nothing is held
        assertEquals(MessageStatus.FAILED, result.status)
        verify(messageDao).transitionStatus(MESSAGE_ID, listOf(MessageStatus.SENDING.name), MessageStatus.FAILED.name)
        assertEquals(emptyList<String>(), repository.heldOfflineMessages().map { it.id })
    }

    @Test
    fun `should hold the next message written offline at once, without waiting for the socket again`() = runTest {
        // Given a first message held for the connection
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity())
        whenever(webSocketRepository.isConnected).thenReturn(MutableStateFlow(false))
        runBlocking { whenever(webSocketRepository.hasMailboxRoute(anyOrNull())).thenReturn(false) }
        whenever(webSocketRepository.awaitConnected(any())).thenReturn(false)
        repository.sendMessage(outgoingMessage())
        verify(webSocketRepository, org.mockito.kotlin.times(1)).awaitConnected(any())

        // When a second one is written after it, the socket still down
        val second = repository.sendMessage(outgoingMessage().copy(id = "message-2", timestamp = outgoingMessage().timestamp + 1))

        // Then it is held too, with no second wait and nothing sent ahead of the first
        assertEquals(MessageStatus.SENDING, second.status)
        verify(webSocketRepository, org.mockito.kotlin.times(1)).awaitConnected(any())
        verify(webSocketRepository, never()).sendRouted(any())
    }

    @Test
    fun `should list every held message oldest first`() = runTest {
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity())
        whenever(webSocketRepository.isConnected).thenReturn(MutableStateFlow(false))
        runBlocking { whenever(webSocketRepository.hasMailboxRoute(anyOrNull())).thenReturn(false) }
        whenever(webSocketRepository.awaitConnected(any())).thenReturn(false)
        repository.sendMessage(outgoingMessage())
        repository.sendMessage(outgoingMessage().copy(id = "message-2", timestamp = outgoingMessage().timestamp + 1))
        whenever(messageDao.getMessageById(MESSAGE_ID)).thenReturn(failedEntity().copy(status = MessageStatus.SENDING.name))
        whenever(messageDao.getMessageById("message-2")).thenReturn(failedEntity(id = "message-2", timestamp = SENT_AT + 1).copy(status = MessageStatus.SENDING.name))

        assertEquals(listOf(MESSAGE_ID, "message-2"), repository.heldOfflineMessages().map { it.id })
    }

    @Test
    fun `should send a replay back to FAILED when the socket drops under it`() = runTest {
        // Given a FAILED row the outbox replays while the socket is down
        givenStoredFailedMessage()
        whenever(webSocketRepository.awaitConnected(any())).thenReturn(false)

        val result = repository.resendMessage(MESSAGE_ID)

        // Then it is FAILED again, not held: nothing would release it
        assertEquals(MessageStatus.FAILED, result?.status)
        verify(messageDao).transitionStatus(MESSAGE_ID, listOf(MessageStatus.SENDING.name), MessageStatus.FAILED.name)
    }

    @Test
    fun `should leave a message of a held mailbox to its link, not to the stale sweep`() = runTest {
        whenever(messageDao.getStaleSendingMessages(any())).thenReturn(listOf(failedEntity().copy(status = MessageStatus.SENDING.name)))
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity())
        whenever(naviaManager.awaitsRatchetSession(OUR_DID, BOB_DID)).thenReturn(false)
        val attachments: OutgoingAttachments = mock { onBlocking { staleState(any()) } doReturn StaleAttachments.NONE }
        val held = repositoryWith(attachments, MailboxHold { it == OUR_DID })

        assertEquals(0, held.failStaleSendingMessages(olderThan = Long.MAX_VALUE))

        verify(messageDao, never()).transitionStatus(any(), any(), org.mockito.kotlin.eq(MessageStatus.FAILED.name))
    }

    @Test
    fun `should keep a message that waits for the socket out of the stale sweep`() = runTest {
        // Given a send waiting for the socket, and a sweep that finds its SENDING row
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity())
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))
        whenever(messageDao.getStaleSendingMessages(any()))
            .thenReturn(listOf(failedEntity().copy(status = MessageStatus.SENDING.name)))
        val socketBack = CompletableDeferred<Boolean>()
        whenever(webSocketRepository.awaitConnected(any())).doSuspendableAnswer { socketBack.await() }
        val sending = async { repository.sendMessage(outgoingMessage()) }
        runCurrent()

        // When the sweep runs during the wait
        val settled = repository.failStaleSendingMessages(olderThan = Long.MAX_VALUE)

        // Then the waiting row is in flight and left alone, so the outbox cannot send it twice
        assertEquals(0, settled)
        socketBack.complete(true)
        assertEquals(MessageStatus.SENT, sending.await().status)
        verify(webSocketRepository).sendRouted(routed("packed"))
    }

    @Test
    fun `should keep a message SENDING when the pair has no Olm session yet`() = runTest {
        givenStoredFailedMessage()
        whenever(messageDao.getMessageById(MESSAGE_ID)).thenReturn(failedEntity(), failedEntity().copy(status = MessageStatus.SENDING.name))
        whenever(naviaManager.packRouted(any(), any(), any())).thenAnswer { throw com.nyx.nyxchat.data.ratchet.RatchetNoSessionException() }

        val result = repository.resendMessage(MESSAGE_ID)

        // Not failed and no retry spent: it waits for the session
        assertEquals(MessageStatus.SENDING, result?.status)
        verify(messageDao, never()).transitionStatus(any(), any(), org.mockito.kotlin.eq(MessageStatus.FAILED.name))
        verify(webSocketRepository, never()).sendRouted(any())
    }

    @Test
    fun `should start the clock of a message at the send when it is left waiting for a session`() = runTest {
        givenStoredFailedMessage()
        whenever(messageDao.getMessageById(MESSAGE_ID)).thenReturn(failedEntity(), failedEntity().copy(status = MessageStatus.SENDING.name))
        whenever(naviaManager.packRouted(any(), any(), any())).thenAnswer { throw com.nyx.nyxchat.data.ratchet.RatchetNoSessionException() }

        repository.resendMessage(MESSAGE_ID)

        verify(messageDao).startClockWhileWaiting(MESSAGE_ID)
    }

    @Test
    fun `should tell the linked devices of a send only while the message has time left`() = runTest {
        for ((expiresAt, told) in listOf<Pair<Long?, Boolean>>(null to true, Long.MAX_VALUE to true, 1L to false)) {
            val sync: com.nyx.nyxchat.domain.sync.SentSync = mock()
            val withSync = MessageRepositoryImpl(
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
                chatDeleteOutboxDao = mock(),
                outgoingAttachments = NoOutgoingAttachments,
                whistleWire = wire,
                sync = dagger.Lazy { sync },
            )
            whenever(messageDao.getMessageById(MESSAGE_ID)).thenReturn(failedEntity(expiresAt = expiresAt))
            whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity())
            whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))

            withSync.resendMessage(MESSAGE_ID)

            if (told) verify(sync).sent(any(), any(), any(), any()) else verify(sync, never()).sent(any(), any(), any(), anyOrNull())
        }
    }

    @Test
    fun `should tell our other devices when a message left, not when it was written`() = runTest {
        val sync: com.nyx.nyxchat.domain.sync.SentSync = mock()
        val withSync = MessageRepositoryImpl(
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
            chatDeleteOutboxDao = mock(),
            outgoingAttachments = NoOutgoingAttachments,
            whistleWire = wire,
            sync = dagger.Lazy { sync },
        )
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity())
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))
        val before = System.currentTimeMillis()

        // Written long ago; the row has the time it left once a send has settled, and none until then
        for (rowSentAt in listOf(null, 5_000L)) {
            whenever(messageDao.getMessageById(MESSAGE_ID)).thenReturn(failedEntity().copy(sentAt = rowSentAt))
            withSync.resendMessage(MESSAGE_ID)
        }

        val told = argumentCaptor<Long>()
        verify(sync, times(2)).sent(any(), any(), eq(SENT_AT), told.capture())
        assertTrue(told.firstValue in before..System.currentTimeMillis())
        assertEquals(5_000L, told.secondValue)
    }

    @Test
    fun `should not send a message the sweep deleted while it was being packed`() = runTest {
        var deleted = false
        whenever(messageDao.getMessageById(MESSAGE_ID)).thenAnswer { if (deleted) null else failedEntity(expiresAt = 1L) }
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity())
        whenever(naviaManager.packRouted(any(), any(), any())).thenAnswer {
            deleted = true
            routed("packed")
        }

        repository.resendMessage(MESSAGE_ID)

        verify(webSocketRepository, never()).sendRouted(any())
        verify(naviaManager, never()).insert(any(), any(), any())
    }

    @Test
    fun `should leave a message waiting for an Olm session to the session, not the stale sweep`() = runTest {
        val recent = failedEntity(timestamp = System.currentTimeMillis() - 60_000L).copy(status = MessageStatus.SENDING.name)
        whenever(messageDao.getStaleSendingMessages(any())).thenReturn(listOf(recent))
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity())
        whenever(naviaManager.awaitsRatchetSession(OUR_DID, BOB_DID)).thenReturn(true)

        val settled = repository.failStaleSendingMessages(olderThan = Long.MAX_VALUE)

        assertEquals(0, settled)
        verify(messageDao, never()).transitionStatus(any(), any(), org.mockito.kotlin.eq(MessageStatus.FAILED.name))
    }

    @Test
    fun `should never fail a message for the time it has waited for an Olm session`() = runTest {
        val old = failedEntity(timestamp = System.currentTimeMillis() - 365L * 24 * 3600 * 1000).copy(status = MessageStatus.SENDING.name)
        whenever(messageDao.getStaleSendingMessages(any())).thenReturn(listOf(old))
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity())
        whenever(naviaManager.awaitsRatchetSession(OUR_DID, BOB_DID)).thenReturn(true)

        val settled = repository.failStaleSendingMessages(olderThan = Long.MAX_VALUE)

        assertEquals(0, settled)
    }

    @Test
    fun `should fail a message still waiting for a session in a chat that was closed`() = runTest {
        val waiting = failedEntity().copy(status = MessageStatus.SENDING.name)
        whenever(messageDao.getStaleSendingMessages(any())).thenReturn(listOf(waiting))
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity().copy(status = ConversationStatus.CLOSED.name))
        whenever(naviaManager.awaitsRatchetSession(OUR_DID, BOB_DID)).thenReturn(true)

        assertEquals(1, repository.failStaleSendingMessages(olderThan = Long.MAX_VALUE))
    }

    @Test
    fun `should show a message as sent while it waits only for the other side`() = runTest {
        val waiting = failedEntity().copy(status = MessageStatus.SENDING.name)
        whenever(messageDao.getMessagesWithAttachmentsForConversationWindow(any(), any())).thenReturn(flowOf(listOf(MessageWithAttachments(waiting, emptyList()))))
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity())

        for ((awaitsKeys, refusedApp, shown) in listOf(
            Triple(true, null, MessageStatus.SENT),
            Triple(false, null, MessageStatus.SENDING),
            Triple(true, UpdateRequired(minClient = 9L), MessageStatus.SENDING),
        )) {
            whenever(naviaManager.awaitsRatchetSession(OUR_DID, BOB_DID)).thenReturn(awaitsKeys)
            whenever(webSocketRepository.updateRequired).thenReturn(MutableStateFlow(refusedApp))

            val window = repository.getMessageWindow(DIRECT_ID, flowOf(10)).first()

            assertEquals("awaits keys $awaitsKeys, app refused ${refusedApp != null}", listOf(shown), window.messages.map { it.status })
        }
    }

    @Test
    fun `should show a message this linked device holds back until its contact can know it as sending`() = runTest {
        val waiting = failedEntity().copy(status = MessageStatus.SENDING.name)
        whenever(messageDao.getMessagesWithAttachmentsForConversationWindow(any(), any())).thenReturn(flowOf(listOf(MessageWithAttachments(waiting, emptyList()))))
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity())
        whenever(messageDao.getAwaitingRecipientDids(any())).thenReturn(emptyList())
        whenever(naviaManager.awaitsRatchetSession(OUR_DID, BOB_DID)).thenReturn(true)
        val introductions: Introductions = mock()
        repository = repositoryWith(NoOutgoingAttachments, introductions = introductions)

        for ((known, shown) in listOf(false to MessageStatus.SENDING, true to MessageStatus.SENT)) {
            whenever(introductions.knownFrom(OUR_DID, BOB_DID)).thenReturn(known)

            val window = repository.getMessageWindow(DIRECT_ID, flowOf(10)).first()

            assertEquals("known $known", listOf(shown), window.messages.map { it.status })
        }
    }

    @Test
    fun `should send what waited for a session once the session exists`() = runTest {
        val waiting = failedEntity().copy(status = MessageStatus.SENDING.name)
        whenever(conversationDao.findAnyConversationCandidates(BOB_DID)).thenReturn(listOf(directConversationEntity()))
        whenever(messageDao.getStaleSendingMessages(any())).thenReturn(listOf(waiting))
        whenever(messageDao.getMessageById(MESSAGE_ID)).thenReturn(waiting)
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity())
        whenever(messageDao.getAwaitingRecipientRows(any())).thenReturn(emptyList())
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))

        repository.flushAwaitingSession(OUR_DID, BOB_DID)

        verify(webSocketRepository).sendRouted(routed("packed"))
    }

    // resending after a session was lost

    private suspend fun givenOwnSentMessage() {
        val sent = failedEntity().copy(status = MessageStatus.SENT.name)
        whenever(conversationDao.findAnyConversationCandidates(BOB_DID)).thenReturn(listOf(directConversationEntity()))
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity())
        whenever(messageDao.getOwnMessagesSince(any(), any(), any(), any(), any(), any(), any())).thenReturn(listOf(sent))
        whenever(messageDao.getRecipientRowsSince(any(), any(), any(), any(), any(), any())).thenReturn(emptyList())
        whenever(messageDao.getMessageById(MESSAGE_ID)).thenReturn(sent)
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))
    }

    @Test
    fun `should resend only the messages the peer has not confirmed when it names no have_until, at most 500 of the last 30 days`() = runTest {
        givenOwnSentMessage()
        val before = System.currentTimeMillis()

        repository.resendUndelivered(OUR_DID, BOB_DID, haveUntil = null)

        val statuses = argumentCaptor<List<String>>()
        val after = argumentCaptor<Long>()
        val heldStatuses = argumentCaptor<List<String>>()
        val limit = argumentCaptor<Int>()
        verify(messageDao).getOwnMessagesSince(
            org.mockito.kotlin.eq(DIRECT_ID),
            org.mockito.kotlin.eq(BOB_DID),
            statuses.capture(),
            after.capture(),
            heldStatuses.capture(),
            any(),
            limit.capture(),
        )
        assertEquals(listOf(MessageStatus.SENT.name), statuses.firstValue)
        assertEquals(emptyList<String>(), heldStatuses.firstValue)
        assertEquals(AppConstants.Ratchet.MAX_RESEND_PER_PEER, limit.firstValue)
        assertEquals(500, limit.firstValue)
        assertTrue(after.firstValue in (before - AppConstants.Ratchet.RESEND_MAX_AGE_MS)..(System.currentTimeMillis() - AppConstants.Ratchet.RESEND_MAX_AGE_MS))
        // Under the same id
        val envelope = argumentCaptor<String>()
        verify(naviaManager).packRouted(envelope.capture(), org.mockito.kotlin.eq(OUR_DID), org.mockito.kotlin.eq(BOB_DID))
        assertEquals(MESSAGE_ID, JSONObject(envelope.firstValue).getString("id"))
    }

    @Test
    fun `should resend a SENT row only when newer than have_until, since the peer holds the rest and its receipt was held`() = runTest {
        givenOwnSentMessage()
        val now = System.currentTimeMillis()

        // A cut-off inside the window bounds every status alike
        repository.resendUndelivered(OUR_DID, BOB_DID, haveUntil = now - 60_000L)
        // One older than the window is lifted to the window's edge
        repository.resendUndelivered(OUR_DID, BOB_DID, haveUntil = 1L)

        val statuses = argumentCaptor<List<String>>()
        val after = argumentCaptor<Long>()
        val heldStatuses = argumentCaptor<List<String>>()
        val heldAfter = argumentCaptor<Long>()
        verify(messageDao, org.mockito.kotlin.times(2)).getOwnMessagesSince(any(), any(), statuses.capture(), after.capture(), heldStatuses.capture(), heldAfter.capture(), any())
        assertEquals(listOf(MessageStatus.DELIVERED.name, MessageStatus.READ.name), heldStatuses.firstValue)
        assertEquals(listOf(MessageStatus.SENT.name), statuses.firstValue)
        assertEquals(now - 60_000L, heldAfter.firstValue)
        assertEquals(heldAfter.firstValue, after.firstValue)
        assertTrue(heldAfter.secondValue >= now - AppConstants.Ratchet.RESEND_MAX_AGE_MS)
        assertEquals(heldAfter.secondValue, after.secondValue)
    }

    @Test
    fun `should bound the rows of a group peer the same way, an undelivered copy and a delivered one alike by have_until`() = runTest {
        givenOwnSentMessage()
        val now = System.currentTimeMillis()

        repository.resendUndelivered(OUR_DID, BOB_DID, haveUntil = now - 60_000L)

        val statuses = argumentCaptor<List<String>>()
        val after = argumentCaptor<Long>()
        val heldStatuses = argumentCaptor<List<String>>()
        val heldAfter = argumentCaptor<Long>()
        verify(messageDao).getRecipientRowsSince(org.mockito.kotlin.eq(BOB_DID), statuses.capture(), after.capture(), heldStatuses.capture(), heldAfter.capture(), any())
        assertEquals(listOf(MessageStatus.SENT.name), statuses.firstValue)
        assertEquals(listOf(MessageStatus.DELIVERED.name), heldStatuses.firstValue)
        assertEquals(now - 60_000L, heldAfter.firstValue)
        assertEquals(heldAfter.firstValue, after.firstValue)
    }

    @Test
    fun `should carry the message's own time in a resend of history`() = runTest {
        givenOwnSentMessage()

        repository.resendUndelivered(OUR_DID, BOB_DID, haveUntil = null)

        val envelope = argumentCaptor<String>()
        verify(naviaManager).packRouted(envelope.capture(), org.mockito.kotlin.eq(OUR_DID), org.mockito.kotlin.eq(BOB_DID))
        assertEquals(SENT_AT, JSONObject(envelope.firstValue).getLong("sent_at"))
    }

    @Test
    fun `should leave the time it was written out of a whistle's resend of history`() = runTest {
        givenOwnSentMessage()
        val whistle = directConversationEntity().copy(type = ConversationType.WHISTLE.name)
        whenever(conversationDao.findAnyConversationCandidates(BOB_DID)).thenReturn(listOf(whistle))
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(whistle)

        repository.resendUndelivered(OUR_DID, BOB_DID, haveUntil = null)

        assertTrue(JSONObject(wire.sent.single().envelope).isNull("sent_at"))
    }

    @Test
    fun `should leave the time it was written out of the user's Retry`() = runTest {
        givenStoredFailedMessage()
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))

        repository.resendMessage(MESSAGE_ID, byUser = true)

        val envelope = argumentCaptor<String>()
        verify(naviaManager).packRouted(envelope.capture(), any(), any())
        assertTrue(JSONObject(envelope.firstValue).isNull("sent_at"))
    }

    @Test
    fun `should send the descriptor of an attachment message again when its blobs are still there`() = runTest {
        givenOwnSentMessage()
        val attachments: OutgoingAttachments = mock()
        whenever(attachments.hasItems(MESSAGE_ID)).thenReturn(true)
        whenever(attachments.descriptorReplayable(MESSAGE_ID)).thenReturn(true)
        whenever(attachments.payloadOf(any(), any(), any(), any(), anyOrNull(), any())).thenReturn(AttachmentPayload(JSONObject().put("items", org.json.JSONArray()), "fallback", setOf(BOB_DID)))

        repositoryWith(attachments).resendUndelivered(OUR_DID, BOB_DID, haveUntil = null)

        val envelope = argumentCaptor<String>()
        verify(naviaManager).packRouted(envelope.capture(), org.mockito.kotlin.eq(OUR_DID), org.mockito.kotlin.eq(BOB_DID))
        assertEquals(MESSAGE_ID, JSONObject(envelope.firstValue).getString("id"))
        assertEquals("https://didcomm.org/navia-media/1.0/attachment", JSONObject(envelope.firstValue).getString("type"))
        // Nothing about the row or its items moved
        verify(attachments, never()).replayOf(any())
        verify(attachments, never()).resumeClaimed(any())
    }

    @Test
    fun `should leave an attachment message past its replay window for the user to resend as a new message`() = runTest {
        givenOwnSentMessage()
        val attachments: OutgoingAttachments = mock()
        whenever(attachments.hasItems(MESSAGE_ID)).thenReturn(true)
        whenever(attachments.descriptorReplayable(MESSAGE_ID)).thenReturn(false)

        repositoryWith(attachments).resendUndelivered(OUR_DID, BOB_DID, haveUntil = null)

        verify(naviaManager, never()).packRouted(any(), any(), any())
        verify(attachments, never()).replayOf(any())
    }

    @Test
    fun `should never put a system line on the wire, whatever selected it`() = runTest {
        // A timer line has no sender, so a row of it reads as ours to a query that only excludes the peer
        val line = failedEntity().copy(
            status = MessageStatus.READ.name,
            senderId = "",
            content = """{"k":"timer","secs":86400}""",
            type = MessageType.SYSTEM.name,
        )
        givenOwnSentMessage()
        whenever(messageDao.getOwnMessagesSince(any(), any(), any(), any(), any(), any(), any())).thenReturn(listOf(line))

        repository.resendUndelivered(OUR_DID, BOB_DID, haveUntil = 0L)

        verify(naviaManager, never()).packRouted(any(), any(), any())
        verify(webSocketRepository, never()).sendRouted(any())
    }

    @Test
    fun `should list the pairs a session is awaited for, a direct message left SENDING and a group copy waiting`() = runTest {
        val sending = failedEntity().copy(status = MessageStatus.SENDING.name)
        whenever(messageDao.getStaleSendingMessages(any())).thenReturn(listOf(sending))
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity())
        whenever(messageDao.getAllAwaitingRecipientRows()).thenReturn(
            listOf(com.nyx.nyxchat.data.local.database.entity.MessageRecipientEntity("group-message", BOB_DID, MessageRecipientStatus.AWAITING_SESSION.name, 1L)),
        )
        whenever(messageDao.getMessageById("group-message")).thenReturn(failedEntity(id = "group-message", conversationId = GROUP_ID))
        whenever(groupRepository.getOurGroupDid(GROUP_ID)).thenReturn("did:key:zOurGroupDid000000000")

        val pairs = repository.pairsAwaitingSession()

        assertEquals(listOf("did:key:zOurGroupDid000000000" to BOB_DID, OUR_DID to BOB_DID).toSet(), pairs.toSet())
    }

    @Test
    fun `should leave the conversation timestamp alone when replaying`() = runTest {
        // Given - a replayed backlog must not reshuffle the chat list
        givenStoredFailedMessage()
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))

        // When
        repository.resendMessage(MESSAGE_ID)

        // Then
        verify(conversationDao, never()).updateTimestamp(any(), any(), any())
    }

    @Test
    fun `should report nothing for a message that is no longer stored`() = runTest {
        // Given
        whenever(messageDao.getMessageById(MESSAGE_ID)).thenReturn(null)

        // When
        val result = repository.resendMessage(MESSAGE_ID)

        // Then
        assertNull(result)
        verify(naviaManager, never()).packRouted(any(), any(), any())
    }

    @Test
    fun `should fan a replayed group message out to every member under the original id`() = runTest {
        // Given - a group of four; a resend has to reach the three who never got it
        whenever(messageDao.getMessageById(MESSAGE_ID)).thenReturn(failedEntity(conversationId = GROUP_ID))
        whenever(conversationDao.getConversationById(GROUP_ID)).thenReturn(groupConversationEntity())
        whenever(groupRepository.getOurGroupDid(GROUP_ID)).thenReturn(OUR_DID)
        whenever(groupRepository.getOtherMemberDids(GROUP_ID))
            .thenReturn(listOf("did:key:zBobGroup00000000000", "did:key:zCarolGroup0000000000", "did:key:zDavidGroup0000000000"))
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))

        // When
        val result = repository.resendMessage(MESSAGE_ID)

        // Then - one encryption per recipient, all under the id the members already know
        assertEquals(MessageStatus.SENT, result?.status)
        val envelopes = argumentCaptor<String>()
        verify(naviaManager, org.mockito.kotlin.times(3)).packRouted(envelopes.capture(), any(), any())
        envelopes.allValues.forEach { assertEquals(MESSAGE_ID, JSONObject(it).getString("id")) }
        verify(webSocketRepository, org.mockito.kotlin.times(3)).sendRouted(routed("packed"))
    }

    @Test
    fun `should settle a cancelled resend as FAILED rather than stranding it in SENDING`() = runTest {
        // Given - the socket write is interrupted, as it is when a reconnect cancels the sweep
        givenStoredFailedMessage()
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))
        whenever(webSocketRepository.sendRouted(routed("packed")))
            .thenThrow(CancellationException("outbox sweep cancelled"))

        // When
        assertThrows(CancellationException::class.java) {
            kotlinx.coroutines.runBlocking { repository.resendMessage(MESSAGE_ID) }
        }

        // Then - the row is settled on the way out. Nothing else revisits a SENDING row, so
        // leaving it there hides the message from the outbox and spins in the chat forever.
        verify(messageDao).transitionStatus(MESSAGE_ID, listOf(MessageStatus.SENDING.name), MessageStatus.FAILED.name)
    }

    @Test
    fun `should settle rows stranded in SENDING`() = runTest {
        // Given
        whenever(messageDao.getStaleSendingMessages(1_000L)).thenReturn(
            listOf(failedEntity(id = "stranded-1"), failedEntity(id = "stranded-2")),
        )

        // When
        val settled = repository.failStaleSendingMessages(olderThan = 1_000L)

        // Then
        assertEquals(2, settled)
        verify(messageDao).transitionStatus("stranded-1", listOf(MessageStatus.SENDING.name), MessageStatus.FAILED.name)
        verify(messageDao).transitionStatus("stranded-2", listOf(MessageStatus.SENDING.name), MessageStatus.FAILED.name)
    }

    @Test
    fun `should not count a stranded row a receipt already delivered`() = runTest {
        // Given - a receipt moved stranded-2 to DELIVERED after the stale query read it
        whenever(messageDao.getStaleSendingMessages(1_000L)).thenReturn(
            listOf(failedEntity(id = "stranded-1"), failedEntity(id = "stranded-2")),
        )
        whenever(messageDao.transitionStatus(org.mockito.kotlin.eq("stranded-2"), any(), any())).thenReturn(0)

        // When
        val settled = repository.failStaleSendingMessages(olderThan = 1_000L)

        // Then - only the row that actually moved counts, and the delivered one keeps its status
        assertEquals(1, settled)
    }

    @Test
    fun `should leave a send this process is still running alone`() = runTest {
        // Given - a resend of an old message. Its timestamp is the original write time, so the
        // stale query matches it the moment it starts.
        givenStoredFailedMessage()
        whenever(messageDao.getStaleSendingMessages(any())).thenReturn(listOf(failedEntity()))
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))
        var settledWhileInFlight = -1
        whenever(webSocketRepository.sendRouted(routed("packed"))).thenAnswer {
            settledWhileInFlight = kotlinx.coroutines.runBlocking {
                repository.failStaleSendingMessages(olderThan = System.currentTimeMillis())
            }
            Unit
        }

        // When
        val result = repository.resendMessage(MESSAGE_ID)

        // Then - settling it mid-flight would hand the outbox a message that is still on the wire
        assertEquals(0, settledWhileInFlight)
        assertEquals(MessageStatus.SENT, result?.status)
    }

    @Test
    fun `should hand back failed messages oldest first`() = runTest {
        // Given - the DAO query is newest first
        whenever(messageDao.getDirectMessagesWithFailedRecipients()).thenReturn(emptyList())
        whenever(messageDao.getMessagesWithFailedRecipients()).thenReturn(emptyList())
        whenever(messageDao.getFailedMessages()).thenReturn(
            listOf(
                failedEntity(id = "newest", timestamp = 3_000L),
                failedEntity(id = "middle", timestamp = 2_000L),
                failedEntity(id = "oldest", timestamp = 1_000L),
            ),
        )

        // When
        val failed = repository.getFailedMessages()

        // Then - the outbox replays in the order the user wrote them
        assertEquals(listOf("oldest", "middle", "newest"), failed.map { it.id })
    }

    /** A new 1:1 message, as the send use case hands it over. */
    private fun outgoingMessage() = Message(
        id = MESSAGE_ID,
        conversationId = DIRECT_ID,
        senderId = OUR_DID,
        content = CONTENT,
        timestamp = SENT_AT,
        status = MessageStatus.SENDING,
        type = MessageType.TEXT,
    )

    private suspend fun givenStoredFailedMessage() {
        whenever(messageDao.getMessageById(MESSAGE_ID)).thenReturn(failedEntity())
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversationEntity())
    }

    private fun failedEntity(
        id: String = MESSAGE_ID,
        timestamp: Long = SENT_AT,
        conversationId: String = DIRECT_ID,
        expiresAt: Long? = null,
    ) = MessageEntity(
        id = id,
        wireId = id,
        conversationId = conversationId,
        senderId = OUR_DID,
        content = CONTENT,
        timestamp = timestamp,
        status = MessageStatus.FAILED.name,
        type = MessageType.TEXT.name,
        expiresAt = expiresAt,
    )

    private fun directConversationEntity(): ConversationEntity = ConversationMapper.toEntity(
        Conversation(
            id = DIRECT_ID,
            name = "Bob",
            participants = listOf(
                participant(OUR_DID, "Alice", isCurrentUser = true),
                participant(BOB_DID, "Bob", isCurrentUser = false),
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

    private fun groupConversationEntity(): ConversationEntity = ConversationMapper.toEntity(
        Conversation(
            id = GROUP_ID,
            name = "Projekat",
            participants = listOf(
                participant(OUR_DID, "Alice", isCurrentUser = true),
                participant(BOB_DID, "Bob", isCurrentUser = false),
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

    private fun participant(did: String, name: String, isCurrentUser: Boolean) = Participant(
        userId = did,
        displayName = name,
        avatarUrl = null,
        role = ParticipantRole.MEMBER,
        joinedAt = 0L,
        isCurrentUser = isCurrentUser,
    )

    @Test
    fun `should settle only the rows of the mailbox whose link came up`() = runTest {
        val held = MailboxHold { it.startsWith("did:mb:") }
        val repository = repositoryWith(NoOutgoingAttachments, held)
        whenever(messageDao.getStaleSendingMessages(any())).thenReturn(listOf(failedEntity().copy(id = "main-row", status = MessageStatus.SENDING.name)))
        whenever(messageDao.getMessagesWithStaleSendingRecipients(any())).thenReturn(listOf("main-group", "own-group"))
        whenever(messageDao.getMessageById("main-group")).thenReturn(failedEntity().copy(id = "main-group"))
        whenever(messageDao.getMessageById("own-group")).thenReturn(failedEntity().copy(id = "own-group", senderId = "did:mb:one"))

        repository.failStaleSendingMessagesOf("did:mb:one", olderThan = 500L)

        verify(messageDao, never()).transitionStatus(org.mockito.kotlin.eq("main-row"), any(), any())
        verify(messageDao, never()).failStaleSendingRecipients(org.mockito.kotlin.eq("main-group"), any(), any())
        verify(messageDao).failStaleSendingRecipients(org.mockito.kotlin.eq("own-group"), any(), any())
    }
}

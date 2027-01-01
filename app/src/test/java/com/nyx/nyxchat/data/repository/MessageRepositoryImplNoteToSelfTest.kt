package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.attachments.transfer.AttachmentPayload
import com.nyx.nyxchat.data.attachments.transfer.NoOutgoingAttachments
import com.nyx.nyxchat.data.attachments.transfer.OutgoingAttachments
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.local.database.mapper.MessageMapper
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.domain.control.ChatTimer
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.ReplyKind
import com.nyx.nyxchat.domain.model.ReplyTo
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.sync.SentSync
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The note to self in [MessageRepositoryImpl]: the conversation has no recipient, so a message is
 * stored as sent and no path that carries one to a peer is ever entered, whichever way the message
 * arrives (text, reply, link preview, a resend, an uploaded descriptor).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class MessageRepositoryImplNoteToSelfTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val messageDao: MessageDao = mock()
    private val conversationDao: ConversationDao = mock()
    private val naviaManager: NaviaManager = mock()
    private val webSocketRepository: WebSocketRepository = mock()
    private val groupRepository: GroupRepository = mock()
    private val groupRosterOutboxDao: com.nyx.nyxchat.data.local.database.dao.GroupRosterOutboxDao = mock()
    private val mediatorAuthAdvertiser: com.nyx.nyxchat.data.navia.MediatorAuthAdvertiser = mock()

    private val sync: SentSync = mock()

    private val uploadedAttachments = object : OutgoingAttachments by NoOutgoingAttachments {
        override suspend fun payloadOf(
            messageId: String,
            caption: String,
            recipientDids: List<String>,
            conversationType: ConversationType,
            timer: ChatTimer?,
            viewOnce: Boolean,
        ) = AttachmentPayload(JSONObject().put("items", JSONArray()), "", emptySet())
    }

    private val transaction = object : DatabaseTransactionRunner {
        override suspend fun <R> invoke(block: suspend () -> R): R = block()
    }

    private val repository = MessageRepositoryImpl(
        messageDao = messageDao,
        conversationDao = conversationDao,
        groupMemberDao = mock(),
        groupInviteDao = mock(),
        groupRosterOutboxDao = groupRosterOutboxDao,
        contactDao = mock(),
        naviaManager = naviaManager,
        webSocketRepository = webSocketRepository,
        groupRepository = groupRepository,
        transaction = transaction,
        mediatorAuthAdvertiser = mediatorAuthAdvertiser,
        chatDeleteOutboxDao = org.mockito.kotlin.mock(),
        outgoingAttachments = uploadedAttachments,
        whistleWire = com.nyx.nyxchat.data.whistle.NoWhistleWire,
        sync = dagger.Lazy { sync },
    )

    @Before
    fun setUp() = runTest {
        whenever(webSocketRepository.isConnected).thenReturn(MutableStateFlow(true))
        runBlocking { whenever(webSocketRepository.hasMailboxRoute(anyOrNull())).thenReturn(false) }
        whenever(webSocketRepository.awaitConnected(any())).thenReturn(true)
        whenever(messageDao.transitionStatus(any(), any(), any())).thenReturn(1)
        whenever(messageDao.stampLifetime(any(), anyOrNull())).thenReturn(0)
        whenever(conversationDao.getConversationById(NOTE_ID)).thenReturn(noteEntity())
    }

    private fun noteEntity(): ConversationEntity = ConversationMapper.toEntity(Conversation.noteToSelf(id = NOTE_ID, updatedAt = 1L))

    private fun message(id: String = MESSAGE_ID, status: MessageStatus = MessageStatus.SENDING, replyTo: ReplyTo? = null) = Message(
        id = id,
        conversationId = NOTE_ID,
        senderId = Conversation.NOTE_TO_SELF_USER_ID,
        content = "remember the milk",
        timestamp = 1_700_000_000_000L,
        status = status,
        type = MessageType.TEXT,
        replyTo = replyTo,
    )

    /** What a send must never reach for a conversation with nobody to send to. */
    private suspend fun verifyNothingLeft() {
        verifyNoInteractions(naviaManager)
        verify(webSocketRepository, never()).sendRouted(any())
        verify(webSocketRepository, never()).sendRoutedUnconfirmed(any())
        verify(webSocketRepository, never()).sendRoutedAndConfirm(any(), any())
        verifyNoInteractions(groupRosterOutboxDao)
        verifyNoInteractions(mediatorAuthAdvertiser)
        verifyNoInteractions(groupRepository)
    }

    // sending

    @Test
    fun `should store a note as sent at once and never pack or send it`() = runTest {
        // When
        val sent = repository.sendMessage(message())

        // Then
        assertEquals(MessageStatus.SENT, sent.status)
        val row = argumentCaptor<com.nyx.nyxchat.data.local.database.entity.MessageEntity>()
        verify(messageDao).insertMessage(row.capture())
        assertEquals(MessageStatus.SENT.name, row.firstValue.status)
        verify(conversationDao).updateTimestamp(eq(NOTE_ID), eq(1_700_000_000_000L), any())
        verify(conversationDao, never()).incrementUnreadCount(any(), any())
        verify(messageDao, never()).transitionStatus(any(), any(), any())
        verifyNothingLeft()
    }

    @Test
    fun `should hand a note to the sync outbox as a chat message with no peer frame`() = runTest {
        // When
        repository.sendMessage(message())

        // Then - the outbox gets the document under the note's own id and the time it was written
        val envelope = argumentCaptor<String>()
        verify(sync).sent(eq(NOTE_ID), envelope.capture(), eq(1_700_000_000_000L), anyOrNull())
        assertEquals(MESSAGE_ID, JSONObject(envelope.firstValue).getString("id"))
        assertEquals(DidCommTypes.CHAT_MESSAGE, JSONObject(envelope.firstValue).getString("type"))
        assertEquals("remember the milk", JSONObject(envelope.firstValue).getString("body"))
        verifyNothingLeft()
    }

    @Test
    fun `should keep a reply in the note without sending it`() = runTest {
        // When
        val sent = repository.sendMessage(message(replyTo = ReplyTo(id = "earlier", senderId = Conversation.NOTE_TO_SELF_USER_ID, kind = ReplyKind.TEXT, text = "milk")))

        // Then
        assertEquals(MessageStatus.SENT, sent.status)
        assertEquals("earlier", sent.replyTo?.id)
        verifyNothingLeft()
    }

    @Test
    fun `should keep a message with a link preview, thumbnail included, without sending it`() = runTest {
        // Given
        val preview = com.nyx.nyxchat.domain.model.LinkPreview(url = "https://example.org", title = "Example", description = null, thumb = byteArrayOf(1, 2))

        // When
        val sent = repository.sendMessage(message().copy(linkPreview = preview))

        // Then - the thumbnail row is written, as in any conversation but a whistle
        assertEquals(MessageStatus.SENT, sent.status)
        verify(messageDao).insertThumb(any())
        verifyNothingLeft()
    }

    @Test
    fun `should still send a message of another conversation`() = runTest {
        // Given - a direct conversation, to prove the guard is by type and not for everything
        val direct = Conversation.noteToSelf(id = "direct", updatedAt = 1L).copy(type = ConversationType.DIRECT)
        whenever(conversationDao.getConversationById("direct")).thenReturn(ConversationMapper.toEntity(direct))

        // When
        repository.sendMessage(message().copy(conversationId = "direct"))

        // Then - it is stored SENDING and enters the send path, not settled as a note is
        verify(conversationDao).updateTimestamp(eq("direct"), any(), any())
        val row = argumentCaptor<com.nyx.nyxchat.data.local.database.entity.MessageEntity>()
        verify(messageDao).insertMessage(row.capture())
        assertEquals(MessageStatus.SENDING.name, row.firstValue.status)
    }

    // the other entry points

    @Test
    fun `should settle a note row left sending on a resend, packing nothing`() = runTest {
        // Given - a row stored SENDING in the note, which no current path writes
        val stuck = MessageMapper.toEntity(message())
        whenever(messageDao.getMessageById(MESSAGE_ID)).thenReturn(stuck)

        // When
        val resent = repository.resendMessage(MESSAGE_ID)

        // Then
        assertEquals(MessageStatus.SENT, resent?.status)
        verify(messageDao).transitionStatus(MESSAGE_ID, listOf(MessageStatus.SENDING.name), MessageStatus.SENT.name)
        verifyNothingLeft()
    }

    @Test
    fun `should settle a note row on dispatching an uploaded descriptor, packing nothing`() = runTest {
        // Given
        whenever(messageDao.getMessageById(MESSAGE_ID)).thenReturn(MessageMapper.toEntity(message()))

        // When
        val dispatched = repository.dispatchUploaded(MESSAGE_ID)

        // Then - the descriptor goes to our other devices through the outbox, never to a peer
        assertEquals(MessageStatus.SENT, dispatched?.status)
        val envelope = argumentCaptor<String>()
        verify(sync).sent(eq(NOTE_ID), envelope.capture(), any(), anyOrNull())
        assertEquals(DidCommTypes.ATTACHMENT, JSONObject(envelope.firstValue).getString("type"))
        verifyNothingLeft()
    }

    @Test
    fun `should not replay a note message to failed recipients`() = runTest {
        // Given
        whenever(messageDao.getMessageById(MESSAGE_ID)).thenReturn(MessageMapper.toEntity(message(status = MessageStatus.SENT)))

        // When
        val replayed = repository.resendToFailedRecipients(MESSAGE_ID)

        // Then
        assertEquals(null, replayed)
        verifyNothingLeft()
    }

    @Test
    fun `should send no closing advertise when the note is deleted`() = runTest {
        // Given
        whenever(messageDao.getMessageById(any())).thenReturn(null)

        // When
        repository.deleteConversation(NOTE_ID)

        // Then - the note has no DID of ours to stop receiving on
        verify(conversationDao).deleteConversationById(NOTE_ID)
        verifyNoInteractions(mediatorAuthAdvertiser)
    }

    // creating the note

    @Test
    fun `should create the note once, under a random id, when none exists`() = runTest {
        // Given - none stored; the insert is followed by the read of what it wrote
        whenever(conversationDao.getNoteToSelf()).thenReturn(null)
        val inserted = argumentCaptor<ConversationEntity>()
        whenever(conversationDao.insertConversationIfAbsent(inserted.capture())).thenReturn(1L)
        whenever(conversationDao.getConversationById(any())).thenAnswer { call ->
            inserted.allValues.firstOrNull { it.id == call.getArgument<String>(0) }
        }

        // When
        val note = repository.getOrCreateNoteToSelf()

        // Then
        assertEquals(ConversationType.NOTE_TO_SELF, note.type)
        assertEquals(inserted.firstValue.id, note.id)
        assertNotEquals("A fixed id could be taken by a group the peer named", "note-to-self", note.id)
        assertTrue(note.isPinned)
        assertEquals(1, inserted.allValues.size)
        verifyNothingLeft()
    }

    @Test
    fun `should create exactly one note when two first opens race`() = runTest {
        // Given - none stored, and each read of the table suspends before it answers, so the
        // second open starts while the first has not yet written
        val inserted = mutableListOf<ConversationEntity>()
        whenever(conversationDao.getNoteToSelf()).doSuspendableAnswer {
            yield()
            inserted.firstOrNull()
        }
        whenever(conversationDao.insertConversationIfAbsent(any())).doSuspendableAnswer { call ->
            yield()
            inserted += call.getArgument<ConversationEntity>(0)
            1L
        }
        whenever(conversationDao.getConversationById(any())).thenAnswer { call ->
            inserted.firstOrNull { it.id == call.getArgument<String>(0) }
        }

        // When
        val first = async { repository.getOrCreateNoteToSelf() }
        val second = async { repository.getOrCreateNoteToSelf() }
        val notes = awaitAll(first, second)

        // Then - one row, and both opens got it
        assertEquals(1, inserted.size)
        assertEquals(inserted.single().id, notes[0].id)
        assertEquals(notes[0].id, notes[1].id)
        verify(conversationDao, times(1)).insertConversationIfAbsent(any())
    }

    @Test
    fun `should return the stored note without writing a second`() = runTest {
        // Given
        whenever(conversationDao.getNoteToSelf()).thenReturn(noteEntity())

        // When
        val first = repository.getOrCreateNoteToSelf()
        val second = repository.getOrCreateNoteToSelf()

        // Then
        assertEquals(NOTE_ID, first.id)
        assertEquals(NOTE_ID, second.id)
        verify(conversationDao, never()).insertConversationIfAbsent(any())
        verify(conversationDao, times(0)).insertConversation(any())
    }

    private companion object {
        const val NOTE_ID = "note-1"
        const val MESSAGE_ID = "message-1"
    }
}

package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.attachments.transfer.NoOutgoingAttachments
import com.nyx.nyxchat.data.local.database.dao.ContactDao
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.GroupInviteDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.database.mapper.MessageMapper
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.ReplyKind
import com.nyx.nyxchat.domain.model.ReplyTo
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.IncomingStore
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Unit tests for [MessageRepositoryImpl.saveIncomingMessage] — the store side of an inbound chat
 * message.
 *
 * `IncomingChatMessageHandler` decides *whether* a message is stored; this pins *how*: the row,
 * the conversation timestamp and the unread count, in that order, with the count bumped by a
 * single UPDATE. The chat screen resets the same counter while the receive path runs, so a
 * read-then-write here would drop one side's change.
 */
// Robolectric for Android's org.json, which stores the quote of a reply
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class MessageRepositoryImplIncomingTest {

    private companion object {
        const val CONVERSATION_ID = "group-uuid-1"
        const val MESSAGE_ID = "local-message-1"
        const val WIRE_ID = "message-uuid-1"
        const val SENDER_DID = "did:key:zMemberGroup000000000"
        const val RECEIVED_AT = 1_700_000_000_000L
        const val QUOTED_DID = "did:key:zQuoted00000000"
        const val QUOTED_WIRE_ID = "quoted-wire-1"
    }

    // No message has a tombstone and nothing waits for it, unless a test says so
    private val messageDao: MessageDao = mock {
        onBlocking { isTombstoned(any(), any(), any()) } doReturn false
        onBlocking { getPendingOpsFor(any(), any()) } doReturn emptyList()
    }
    private val conversationDao: ConversationDao = mock()

    private val repository = MessageRepositoryImpl(
        messageDao = messageDao,
        conversationDao = conversationDao,
        groupMemberDao = mock<GroupMemberDao>(),
        groupInviteDao = mock<GroupInviteDao>(),
        groupRosterOutboxDao = mock(),
        contactDao = mock<ContactDao>(),
        naviaManager = mock<NaviaManager>(),
        webSocketRepository = mock<WebSocketRepository>(),
        groupRepository = mock<GroupRepository>(),
        transaction = object : DatabaseTransactionRunner {
            override suspend fun <R> invoke(block: suspend () -> R): R = block()
        },
        mediatorAuthAdvertiser = mock(),
        chatDeleteOutboxDao = org.mockito.kotlin.mock(),
        outgoingAttachments = NoOutgoingAttachments,
        whistleWire = com.nyx.nyxchat.data.whistle.NoWhistleWire,
    )

    @Test
    fun `should store the inbound row as it arrived`() = runTest {
        // When
        repository.saveIncomingMessage(incomingMessage())

        // Then
        val stored = argumentCaptor<MessageEntity>()
        verify(messageDao).insertNewMessage(stored.capture())
        verify(messageDao, never()).insertMessage(any())
        assertEquals(MESSAGE_ID, stored.firstValue.id)
        assertEquals(WIRE_ID, stored.firstValue.wireId)
        assertEquals(CONVERSATION_ID, stored.firstValue.conversationId)
        assertEquals(SENDER_DID, stored.firstValue.senderId)
        assertEquals("zdravo svima", stored.firstValue.content)
        assertEquals(MessageStatus.DELIVERED.name, stored.firstValue.status)
    }

    @Test
    fun `should bump the timestamp and the unread count after the row is written`() = runTest {
        // When
        repository.saveIncomingMessage(incomingMessage())

        // Then - the conversation surfaces at the time the message arrived, and the count moves
        // in one statement
        val order = inOrder(messageDao, conversationDao)
        order.verify(messageDao).insertNewMessage(any())
        order.verify(conversationDao).updateTimestamp(eq(CONVERSATION_ID), eq(RECEIVED_AT), any())
        order.verify(conversationDao).incrementUnreadCount(CONVERSATION_ID, false)
    }

    @Test
    fun `should store a message our other device sent with its timestamp and no unread count`() = runTest {
        assertEquals(IncomingStore.STORED, repository.saveSentCopy(incomingMessage().copy(status = MessageStatus.SENT), null, null))

        val order = inOrder(messageDao, conversationDao)
        order.verify(messageDao).insertNewMessage(any())
        order.verify(conversationDao).updateTimestamp(eq(CONVERSATION_ID), eq(RECEIVED_AT), any())
        verify(conversationDao, never()).incrementUnreadCount(any(), any())
    }

    @Test
    fun `should mark a message our other device sent, so only that device resends it`() = runTest {
        val message = incomingMessage().copy(status = MessageStatus.SENT)

        repository.saveSentCopy(message, null, null)
        repository.saveIncomingMessage(incomingMessage().copy(wireId = "theirs"))

        verify(messageDao).markFromSync(message.senderId, message.wireId)
        verify(messageDao, never()).markFromSync(any(), eq("theirs"))
    }

    @Test
    fun `should store a message the pair of its sender and wire id has not stored yet, and say so`() = runTest {
        assertEquals(IncomingStore.STORED, repository.saveIncomingMessage(incomingMessage()))

        verify(messageDao).findBySenderAndWireId(SENDER_DID, WIRE_ID)
        verify(messageDao).insertNewMessage(any())
    }

    @Test
    fun `should write nothing for a message its sender's wire id has stored already, and say so`() = runTest {
        // Given - a replay: the pair is stored, under a local id of its own
        whenever(messageDao.findBySenderAndWireId(SENDER_DID, WIRE_ID)).thenReturn(mock())

        // When
        val stored = repository.saveIncomingMessage(incomingMessage())

        // Then - no row, no timestamp, no unread bump
        assertEquals(IncomingStore.REPLAY, stored)
        verify(messageDao, never()).insertNewMessage(any())
        verify(messageDao, never()).insertMessage(any())
        verify(conversationDao, never()).updateTimestamp(any(), any(), any())
        verify(conversationDao, never()).incrementUnreadCount(any(), any())
    }

    @Test
    fun `should never recount unread with a read-then-write`() = runTest {
        // When
        repository.saveIncomingMessage(incomingMessage())

        // Then
        verify(conversationDao, never()).recountUnread(any(), any())
    }

    @Test
    fun `should store a reply to an original that is stored and live with its snippet`() = runTest {
        val original = mock<MessageEntity>()
        whenever(messageDao.findBySenderAndWireId(QUOTED_DID, QUOTED_WIRE_ID)).thenReturn(original)

        repository.saveIncomingMessage(incomingMessage(reply = ReplyTo(QUOTED_WIRE_ID, QUOTED_DID, ReplyKind.TEXT, "what it said")))

        assertEquals("what it said", storedReply().text)
    }

    @Test
    fun `should store a reply to an original that only has a tombstone without its snippet`() = runTest {
        whenever(messageDao.isTombstoned(eq(QUOTED_DID), eq(QUOTED_WIRE_ID), any())).thenReturn(true)

        repository.saveIncomingMessage(incomingMessage(reply = ReplyTo(QUOTED_WIRE_ID, QUOTED_DID, ReplyKind.TEXT, "what it said")))

        assertNull(storedReply().text)
    }

    @Test
    fun `should keep the snippet of a reply to an original this device never had`() = runTest {
        repository.saveIncomingMessage(incomingMessage(reply = ReplyTo(QUOTED_WIRE_ID, QUOTED_DID, ReplyKind.TEXT, "what it said")))

        assertEquals("what it said", storedReply().text)
    }

    private suspend fun storedReply(): ReplyTo {
        val stored = argumentCaptor<MessageEntity>()
        verify(messageDao).insertNewMessage(stored.capture())
        return MessageMapper.toDomainModel(stored.firstValue).replyTo!!
    }

    private fun incomingMessage(reply: ReplyTo? = null) = Message(
        id = MESSAGE_ID,
        wireId = WIRE_ID,
        conversationId = CONVERSATION_ID,
        senderId = SENDER_DID,
        content = "zdravo svima",
        timestamp = RECEIVED_AT,
        status = MessageStatus.DELIVERED,
        type = MessageType.TEXT,
        replyTo = reply,
    )
}

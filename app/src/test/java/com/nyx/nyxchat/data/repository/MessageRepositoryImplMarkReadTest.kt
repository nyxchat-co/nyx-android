package com.nyx.nyxchat.data.repository

import androidx.room.Room
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.data.attachments.transfer.NoOutgoingAttachments
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Opening a chat marks every message of the conversation read, not only the ones its window holds. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class MessageRepositoryImplMarkReadTest {

    private lateinit var database: TestAppDatabase
    private lateinit var repository: MessageRepositoryImpl

    @Before
    fun setup() {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = MessageRepositoryImpl(
            messageDao = database.messageDao(),
            conversationDao = database.conversationDao(),
            groupMemberDao = mock(),
            groupInviteDao = mock(),
            groupRosterOutboxDao = mock(),
            contactDao = mock(),
            naviaManager = mock(),
            webSocketRepository = mock(),
            groupRepository = mock(),
            transaction = object : DatabaseTransactionRunner {
                override suspend fun <R> invoke(block: suspend () -> R): R = block()
            },
            mediatorAuthAdvertiser = mock(),
            chatDeleteOutboxDao = org.mockito.kotlin.mock(),
            outgoingAttachments = NoOutgoingAttachments,
            whistleWire = com.nyx.nyxchat.data.whistle.NoWhistleWire,
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `500 unread messages, the chat opens, the unread count is 0`() = runTest {
        database.conversationDao().insertConversation(
            ConversationEntity(
                id = CONVERSATION,
                displayName = "Ana",
                participants = """[{"userId":"did:me","displayName":"Me","role":"OWNER","isCurrentUser":true,"joinedAt":1000},""" +
                    """{"userId":"did:ana","displayName":"Ana","role":"MEMBER","isCurrentUser":false,"joinedAt":1000}]""",
                unreadCount = 500,
                timestamp = 1_000,
                type = "DIRECT",
            ),
        )
        database.messageDao().insertMessages((1..500).map { message("in$it", "did:ana", it.toLong()) })
        database.messageDao().insertMessage(message("ours", "did:me", 1_000, status = "SENT"))

        repository.markConversationAsRead(CONVERSATION)

        assertEquals(0, database.conversationDao().getConversationById(CONVERSATION)?.unreadCount)
        assertEquals("READ", database.messageDao().getMessageById("in1")?.status)
        assertEquals("SENT", database.messageDao().getMessageById("ours")?.status)
    }

    @Test
    fun `marking one of three received messages read leaves two unread and ours uncounted`() = runTest {
        database.conversationDao().insertConversation(
            ConversationEntity(
                id = CONVERSATION,
                displayName = "Ana",
                participants = """[{"userId":"did:me","displayName":"Me","role":"OWNER","isCurrentUser":true,"joinedAt":1000},""" +
                    """{"userId":"did:ana","displayName":"Ana","role":"MEMBER","isCurrentUser":false,"joinedAt":1000}]""",
                unreadCount = 3,
                timestamp = 1_000,
                type = "DIRECT",
            ),
        )
        database.messageDao().insertMessages((1..3).map { message("in$it", "did:ana", it.toLong()) })
        database.messageDao().insertMessage(message("ours", "did:me", 1_000, status = "SENT"))

        repository.markMessagesAsRead(CONVERSATION, listOf("in1"))

        assertEquals(2, database.conversationDao().getConversationById(CONVERSATION)?.unreadCount)
    }

    @Test
    fun `a count with nothing unread behind it is lowered once, and a count that is right is not written again`() = runTest {
        database.conversationDao().insertConversation(
            ConversationEntity(
                id = CONVERSATION,
                displayName = "Ana",
                participants = """[{"userId":"did:me","displayName":"Me","role":"OWNER","isCurrentUser":true,"joinedAt":1000}]""",
                unreadCount = 3,
                timestamp = 1_000,
                type = "DIRECT",
                unreadMention = true,
            ),
        )

        repository.markMessagesAsRead(CONVERSATION, emptyList())

        val healed = database.conversationDao().getConversationById(CONVERSATION)!!
        assertEquals(0 to false, healed.unreadCount to healed.unreadMention)
        val writes = rowsWritten()
        repository.markMessagesAsRead(CONVERSATION, emptyList())
        assertEquals(writes, rowsWritten())
    }

    private fun rowsWritten(): Long = database.openHelper.writableDatabase.query("SELECT total_changes()").use {
        it.moveToFirst()
        it.getLong(0)
    }

    @Test
    fun `a conversation that does not name us never touches our own sending and failed rows`() = runTest {
        database.conversationDao().insertConversation(
            ConversationEntity(
                id = CONVERSATION,
                displayName = "Ana",
                participants = """[{"userId":"did:ana","displayName":"Ana","role":"MEMBER","isCurrentUser":false,"joinedAt":1000}]""",
                unreadCount = 1,
                timestamp = 1_000,
                type = "DIRECT",
            ),
        )
        database.messageDao().insertMessages(
            listOf(
                message("sending", "did:me", 1, status = "SENDING"),
                message("failed", "did:me", 2, status = "FAILED"),
                message("theirs", "did:ana", 3),
            ),
        )

        repository.markConversationAsRead(CONVERSATION)

        assertEquals("SENDING", database.messageDao().getMessageById("sending")?.status)
        assertEquals("FAILED", database.messageDao().getMessageById("failed")?.status)
        assertEquals("DELIVERED", database.messageDao().getMessageById("theirs")?.status)
    }

    private fun message(id: String, sender: String, timestamp: Long, status: String = "DELIVERED") = MessageEntity(
        id = id,
        wireId = id,
        conversationId = CONVERSATION,
        senderId = sender,
        content = "hi",
        timestamp = timestamp,
        status = status,
        type = "TEXT",
    )

    private companion object {
        const val CONVERSATION = "conv-read"
    }
}

package com.nyx.nyxchat.data.local.database.dao

import androidx.room.Room
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.AttachmentEntity
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.database.entity.MessageWithAttachments
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The window query behind the chat: the newest messages of a conversation, never the whole history. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class MessageDaoWindowTest {

    private lateinit var database: TestAppDatabase
    private lateinit var messageDao: MessageDao

    @Before
    fun setup() = runTest {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        messageDao = database.messageDao()
        database.conversationDao().insertConversation(conversation(CONVERSATION))
        database.conversationDao().insertConversation(conversation(OTHER))
        // m01 (oldest) .. m10 (newest), one per second
        messageDao.insertMessages((1..10).map { message("m%02d".format(it), timestamp = it * 1_000L) })
        messageDao.insertMessage(message("other", conversationId = OTHER, timestamp = 99_000))
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `the window holds the newest messages, newest first`() = runTest {
        val window = messageDao.getMessagesWithAttachmentsForConversationWindow(CONVERSATION, 4).first()

        assertEquals(listOf("m10", "m09", "m08", "m07"), window.map { it.message.id })
    }

    @Test
    fun `a larger limit returns more, and a limit past the history returns all of it`() = runTest {
        assertEquals(7, messageDao.getMessagesWithAttachmentsForConversationWindow(CONVERSATION, 7).first().size)

        val all = messageDao.getMessagesWithAttachmentsForConversationWindow(CONVERSATION, 500).first()
        assertEquals((10 downTo 1).map { "m%02d".format(it) }, all.map { it.message.id })
    }

    @Test
    fun `messages with the same timestamp keep a stable order cut by id`() = runTest {
        messageDao.insertMessages(listOf(message("tie-a", timestamp = 20_000), message("tie-b", timestamp = 20_000), message("tie-c", timestamp = 20_000)))

        val window = messageDao.getMessagesWithAttachmentsForConversationWindow(CONVERSATION, 2).first()

        assertEquals(listOf("tie-c", "tie-b"), window.map { it.message.id })
    }

    @Test
    fun `the window carries the attachment items of its messages only`() = runTest {
        database.attachmentDao().insertAttachments(
            listOf(attachment("att-new", "m10"), attachment("att-new-2", "m10", itemIndex = 1), attachment("att-old", "m01")),
        )

        val window = messageDao.getMessagesWithAttachmentsForConversationWindow(CONVERSATION, 3).first()

        assertEquals(listOf("att-new", "att-new-2"), window.first().attachments.map { it.id }.sorted())
        assertEquals(0, window.last().attachments.size)
        // Growing the window reaches the old item
        val all = messageDao.getMessagesWithAttachmentsForConversationWindow(CONVERSATION, 10).first()
        assertEquals(listOf("att-old"), all.last().attachments.map { it.id })
    }

    @Test
    fun `the window emits again when a message changes inside it`() = runTest {
        val emissions = Channel<List<MessageWithAttachments>>(Channel.UNLIMITED)
        val collector = launch {
            messageDao.getMessagesWithAttachmentsForConversationWindow(CONVERSATION, 2).collect { emissions.send(it) }
        }
        assertEquals("text m10", emissions.receive().first().message.content)

        messageDao.applyEdit("m10", "edited", null, null, 5L)

        assertEquals("edited", emissions.receive().first().message.content)
        collector.cancel()
    }

    @Test
    fun `the window query reads the composite index and sorts nothing`() {
        val plan = StringBuilder()
        database.openHelper.writableDatabase.query(
            "EXPLAIN QUERY PLAN SELECT * FROM messages WHERE conversation_id = 'conv-window' ORDER BY timestamp DESC, id DESC LIMIT 201",
        ).use { cursor ->
            while (cursor.moveToNext()) plan.appendLine(cursor.getString(cursor.getColumnCount() - 1))
        }

        assertTrue(plan.toString(), plan.contains("index_messages_conversation_id_timestamp_id"))
        assertFalse(plan.toString(), plan.contains("TEMP B-TREE"))
    }

    @Test
    fun `marking a conversation read reaches every older message from others and leaves ours alone`() = runTest {
        messageDao.insertMessages((1..500).map { message("in$it", timestamp = 100_000L + it, sender = "did:other") })
        messageDao.insertMessage(message("ours", timestamp = 200_000, sender = "did:me"))

        val marked = messageDao.markIncomingAsRead(CONVERSATION, "did:me")

        assertEquals(500 + 10, marked)
        assertEquals("READ", messageDao.getMessageById("in1")?.status)
        assertEquals("SENT", messageDao.getMessageById("ours")?.status)
        // Another conversation is left as it was
        assertEquals("SENT", messageDao.getMessageById("other")?.status)
    }

    @Test
    fun `position is the number of newer messages, null for a message that is not there`() = runTest {
        assertEquals(0, messageDao.positionOf(CONVERSATION, "m10"))
        assertEquals(3, messageDao.positionOf(CONVERSATION, "m07"))
        assertEquals(9, messageDao.positionOf(CONVERSATION, "m01"))
        assertNull(messageDao.positionOf(CONVERSATION, "gone"))
        // A message of another conversation is not this one's
        assertNull(messageDao.positionOf(CONVERSATION, "other"))
    }

    @Test
    fun `position breaks timestamp ties by id like the window does`() = runTest {
        messageDao.insertMessages(listOf(message("tie-a", timestamp = 20_000), message("tie-b", timestamp = 20_000)))

        assertEquals(1, messageDao.positionOf(CONVERSATION, "tie-a"))
        assertEquals(0, messageDao.positionOf(CONVERSATION, "tie-b"))
    }

    @Test
    fun `searchable text is read in keyset pages over the whole conversation without system notices`() = runTest {
        messageDao.insertMessage(message("notice", timestamp = 500, type = "SYSTEM"))

        val first = messageDao.getSearchablePage(CONVERSATION, Long.MIN_VALUE, "", 4)
        val second = messageDao.getSearchablePage(CONVERSATION, first.last().timestamp, first.last().id, 4)
        val third = messageDao.getSearchablePage(CONVERSATION, second.last().timestamp, second.last().id, 4)

        assertEquals(listOf("m01", "m02", "m03", "m04"), first.map { it.id })
        assertEquals(listOf("m05", "m06", "m07", "m08"), second.map { it.id })
        assertEquals(listOf("m09", "m10"), third.map { it.id })
    }

    @Test
    fun `a keyset page does not skip or repeat messages with the same timestamp`() = runTest {
        messageDao.insertMessages(listOf(message("tie-a", timestamp = 20_000), message("tie-b", timestamp = 20_000), message("tie-c", timestamp = 20_000)))

        val first = messageDao.getSearchablePage(CONVERSATION, 10_000, "m10", 2)
        val second = messageDao.getSearchablePage(CONVERSATION, first.last().timestamp, first.last().id, 2)

        assertEquals(listOf("tie-a", "tie-b"), first.map { it.id })
        assertEquals(listOf("tie-c"), second.map { it.id })
    }

    @Test
    fun `resolving wire ids names the quoted originals that are stored in this conversation, by local id`() = runTest {
        val found = messageDao.resolveWireIds(CONVERSATION, listOf("m01", "m05", "gone", "other"))

        assertEquals(setOf("m01", "m05"), found.map { it.id }.toSet())
        assertEquals(setOf("m01", "m05"), found.map { it.wireId }.toSet())
    }

    @Test
    fun `the message holding an attachment is found whatever its age`() = runTest {
        database.attachmentDao().insertAttachments(listOf(attachment("att-old", "m01")))

        val holder = messageDao.getMessageHoldingAttachment(CONVERSATION, "att-old").first()

        assertEquals("m01", holder?.message?.id)
        assertEquals(listOf("att-old"), holder?.attachments?.map { it.id })
        assertNull(messageDao.getMessageHoldingAttachment(CONVERSATION, "nope").first())
    }

    private fun conversation(id: String) = ConversationEntity(
        id = id,
        displayName = "Test",
        participants = """[{"userId":"user1","displayName":"User 1","role":"OWNER","isCurrentUser":true,"joinedAt":1000}]""",
        timestamp = 1_000,
        type = "DIRECT",
    )

    private fun message(
        id: String,
        conversationId: String = CONVERSATION,
        timestamp: Long,
        type: String = "TEXT",
        sender: String = "did:key:zAna",
    ) = MessageEntity(
        id = id,
        wireId = id,
        conversationId = conversationId,
        senderId = sender,
        content = "text $id",
        timestamp = timestamp,
        status = "SENT",
        type = type,
    )

    private fun attachment(id: String, messageId: String, itemIndex: Int = 0) = AttachmentEntity(
        id = id,
        messageId = messageId,
        conversationId = CONVERSATION,
        messageTimestamp = 0,
        itemIndex = itemIndex,
        kind = "IMAGE",
        mediaType = "image/jpeg",
        sniffedType = "image/jpeg",
        filename = null,
        size = 1_000,
        paddedSize = 1_024,
        width = 640,
        height = 480,
        durationMs = null,
        blobId = null,
        blobKey = null,
        digest = null,
        localFile = null,
        sourceUri = null,
        transferState = "REMOTE",
        transferredBytes = 0,
        uploadUrl = null,
        uploadedAt = null,
        peerFetchState = null,
    )

    private companion object {
        const val CONVERSATION = "conv-window"
        const val OTHER = "conv-other"
    }
}

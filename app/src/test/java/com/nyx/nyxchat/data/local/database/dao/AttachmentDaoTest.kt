package com.nyx.nyxchat.data.local.database.dao

import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.AttachmentEntity
import com.nyx.nyxchat.data.local.database.entity.AttachmentPreviewEntity
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.database.entity.MessageWithAttachments
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The `attachments` and `attachment_previews` tables of version 7 (`docs/protocols/attachments.md`, "On the device").
 *
 * An attachment row holds the only copy of its blob key, so it has to go exactly when its message
 * goes (by the foreign key cascade, from a message or a whole conversation) and never at any other
 * time, including when the message row itself is written again.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class AttachmentDaoTest {

    private lateinit var database: TestAppDatabase
    private lateinit var attachmentDao: AttachmentDao
    private lateinit var messageDao: MessageDao
    private lateinit var conversationDao: ConversationDao

    @Before
    fun setup() = runTest {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        attachmentDao = database.attachmentDao()
        messageDao = database.messageDao()
        conversationDao = database.conversationDao()

        conversationDao.insertConversation(conversation(CONVERSATION_ID))
        messageDao.insertMessage(message(MESSAGE_ID))
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `should return a message's attachments in item order`() = runTest {
        // Given
        attachmentDao.insertAttachments(
            listOf(
                attachment(id = "att-2", itemIndex = 2),
                attachment(id = "att-0", itemIndex = 0),
                attachment(id = "att-1", itemIndex = 1),
            ),
        )

        // When
        val stored = attachmentDao.getAttachmentsForMessage(MESSAGE_ID)

        // Then
        assertEquals(listOf("att-0", "att-1", "att-2"), stored.map { it.id })
    }

    @Test
    fun `should store every column, the key bytes included, exactly as written`() = runTest {
        // Given
        val written = attachment(
            id = "att-0",
            blobId = "AAAAAAAAAAAAAAAAAAAAAA",
            blobKey = ByteArray(32) { it.toByte() },
            digest = ByteArray(32) { (31 - it).toByte() },
            localFile = "local.nyxb",
            sourceUri = "content://picker/1",
            transferState = "UPLOADING",
            transferredBytes = 65_536,
            uploadUrl = "https://storage.googleapis.com/upload/session",
            uploadedAt = 1_700_000_000_123,
            peerFetchState = "NONE",
        )

        // When
        attachmentDao.insertAttachments(listOf(written))
        val read = attachmentDao.getAttachment("att-0")

        // Then
        assertEquals(written, read)
        assertArrayEquals(written.blobKey, read?.blobKey)
        assertArrayEquals(written.digest, read?.digest)
    }

    @Test
    fun `should keep one row per message and item index`() = runTest {
        // Given
        attachmentDao.insertAttachments(listOf(attachment(id = "att-0", itemIndex = 0)))

        // When a second row claims the same position
        val failure = runCatching {
            attachmentDao.insertAttachments(listOf(attachment(id = "att-other", itemIndex = 0)))
        }.exceptionOrNull()

        // Then
        assertTrue("expected a constraint failure, got $failure", failure is SQLiteConstraintException)
        assertEquals(listOf("att-0"), attachmentDao.getAttachmentsForMessage(MESSAGE_ID).map { it.id })
    }

    @Test
    fun `should refuse an attachment whose message does not exist`() = runTest {
        // When
        val failure = runCatching {
            attachmentDao.insertAttachments(listOf(attachment(id = "att-0", messageId = "no-such-message")))
        }.exceptionOrNull()

        // Then
        assertTrue("expected a foreign key failure, got $failure", failure is SQLiteConstraintException)
    }

    @Test
    fun `should delete the attachments and their previews with their message`() = runTest {
        // Given
        attachmentDao.insertAttachments(listOf(attachment(id = "att-0")))
        attachmentDao.insertPreview(AttachmentPreviewEntity(attachmentId = "att-0", thumb = byteArrayOf(1, 2), waveform = null))

        // When
        messageDao.deleteMessage(message(MESSAGE_ID))

        // Then
        assertNull(attachmentDao.getAttachment("att-0"))
        assertNull(attachmentDao.getPreview("att-0"))
    }

    @Test
    fun `should delete the attachments and their previews with their conversation`() = runTest {
        // Given
        attachmentDao.insertAttachments(listOf(attachment(id = "att-0")))
        attachmentDao.insertPreview(AttachmentPreviewEntity(attachmentId = "att-0", thumb = null, waveform = byteArrayOf(9)))

        // When
        conversationDao.deleteConversationById(CONVERSATION_ID)

        // Then
        assertNull(attachmentDao.getAttachment("att-0"))
        assertNull(attachmentDao.getPreview("att-0"))
    }

    @Test
    fun `should delete a conversation's attachments when its messages are deleted`() = runTest {
        // Given - the explicit delete MessageRepositoryImpl.deleteConversation runs first
        attachmentDao.insertAttachments(listOf(attachment(id = "att-0")))

        // When
        messageDao.deleteMessagesForConversation(CONVERSATION_ID)

        // Then
        assertNull(attachmentDao.getAttachment("att-0"))
    }

    @Test
    fun `should keep a message's attachments when the message row is written again`() = runTest {
        // Given
        attachmentDao.insertAttachments(listOf(attachment(id = "att-0")))
        attachmentDao.insertPreview(AttachmentPreviewEntity(attachmentId = "att-0", thumb = byteArrayOf(1), waveform = null))

        // When the same message is written again, as a status change through insertMessage does
        messageDao.insertMessage(message(MESSAGE_ID, status = "DELIVERED"))
        messageDao.insertMessages(listOf(message(MESSAGE_ID, status = "READ")))

        // Then the row moved, and its attachment and preview are still there
        assertEquals("READ", messageDao.getMessageById(MESSAGE_ID)?.status)
        assertNotNull(attachmentDao.getAttachment("att-0"))
        assertNotNull(attachmentDao.getPreview("att-0"))
    }

    @Test
    fun `should keep the attachments of a message moved to another conversation`() = runTest {
        // Given
        conversationDao.insertConversation(conversation("live"))
        attachmentDao.insertAttachments(listOf(attachment(id = "att-0")))

        // When the leftover conversation is folded into the live one and deleted
        messageDao.moveMessagesToConversation(CONVERSATION_ID, "live")
        conversationDao.deleteConversationById(CONVERSATION_ID)

        // Then
        assertNotNull(attachmentDao.getAttachment("att-0"))
    }

    @Test
    fun `should replace a preview written again`() = runTest {
        // Given
        attachmentDao.insertAttachments(listOf(attachment(id = "att-0")))
        attachmentDao.insertPreview(AttachmentPreviewEntity(attachmentId = "att-0", thumb = byteArrayOf(1), waveform = null))

        // When
        attachmentDao.insertPreview(AttachmentPreviewEntity(attachmentId = "att-0", thumb = byteArrayOf(2), waveform = byteArrayOf(3)))

        // Then
        val preview = attachmentDao.getPreview("att-0")
        assertArrayEquals(byteArrayOf(2), preview?.thumb)
        assertArrayEquals(byteArrayOf(3), preview?.waveform)
    }

    @Test
    fun `should list every file name a row references`() = runTest {
        // Given
        messageDao.insertMessage(message("message-2"))
        attachmentDao.insertAttachments(
            listOf(
                attachment(id = "att-0", localFile = "a.nyxb"),
                attachment(id = "att-1", itemIndex = 1, localFile = null),
                attachment(id = "att-2", messageId = "message-2", localFile = "b.nyxb"),
            ),
        )

        // When
        val names = attachmentDao.getLocalFileNames()

        // Then
        assertEquals(setOf("a.nyxb", "b.nyxb"), names.toSet())
    }

    @Test
    fun `should list the copy an item is encrypted again from with the files, and no picked URI`() = runTest {
        // Given - an item encrypted again from this device's copy, named before its own file
        // exists, an item from a picked URI, and one in another conversation
        conversationDao.insertConversation(conversation("conversation-2"))
        messageDao.insertMessage(message("message-2").copy(conversationId = "conversation-2"))
        attachmentDao.insertAttachments(
            listOf(
                attachment(id = "att-0", localFile = "new.nyxb", sourceUri = "copy.nyxb", transferState = "PREPARING"),
                attachment(id = "att-1", itemIndex = 1, sourceUri = "content://com.example.documents/document/42", transferState = "PREPARING"),
                attachment(id = "att-2", messageId = "message-2", sourceUri = "other-copy.nyxb", transferState = "PREPARING"),
            ),
        )

        // When / Then - the sweep keeps the copies, and a conversation delete takes its own
        assertEquals(setOf("new.nyxb", "copy.nyxb", "other-copy.nyxb"), attachmentDao.getLocalFileNames().toSet())
        assertEquals(setOf("new.nyxb", "copy.nyxb"), attachmentDao.getLocalFileNamesForConversation(CONVERSATION_ID).toSet())
    }

    @Test
    fun `should load each message of a conversation with its attachments`() = runTest {
        // Given one message with two items and one without any
        messageDao.insertMessage(message("message-2", timestamp = 2_000))
        attachmentDao.insertAttachments(
            listOf(
                attachment(id = "att-1", itemIndex = 1, kind = "FILE", filename = "report.pdf"),
                attachment(id = "att-0", itemIndex = 0),
            ),
        )

        // When
        val rows = messageDao.getMessagesWithAttachmentsForConversationWindow(CONVERSATION_ID, 100).first()

        // Then
        assertEquals(listOf("message-2", MESSAGE_ID), rows.map { it.message.id })
        val items = rows.last().attachments.sortedBy { it.itemIndex }
        assertEquals(listOf("att-0", "att-1"), items.map { it.id })
        assertEquals("report.pdf", items[1].filename)
        assertEquals("FILE", items[1].kind)
        assertTrue(rows.first().attachments.isEmpty())
    }

    @Test
    fun `should emit the conversation again when an attachment row changes`() = runTest {
        // Given
        val emissions = Channel<List<MessageWithAttachments>>(Channel.UNLIMITED)
        val collector = launch {
            messageDao.getMessagesWithAttachmentsForConversationWindow(CONVERSATION_ID, 100).collect { emissions.send(it) }
        }
        assertTrue(emissions.receive().single().attachments.isEmpty())

        // When
        attachmentDao.insertAttachments(listOf(attachment(id = "att-0")))

        // Then
        assertEquals(listOf("att-0"), emissions.receive().single().attachments.map { it.id })
        collector.cancel()
    }

    private fun conversation(id: String) = ConversationEntity(
        id = id,
        displayName = "Ana",
        participants = "[]",
        timestamp = 1_000,
        type = "DIRECT",
    )

    private fun message(
        id: String,
        status: String = "SENT",
        timestamp: Long = 1_000,
    ) = MessageEntity(
        id = id,
        wireId = id,
        conversationId = CONVERSATION_ID,
        senderId = "did:key:zAna",
        content = "caption",
        timestamp = timestamp,
        status = status,
        type = "TEXT",
    )

    private fun attachment(
        id: String,
        messageId: String = MESSAGE_ID,
        itemIndex: Int = 0,
        kind: String = "IMAGE",
        filename: String? = null,
        blobId: String? = null,
        blobKey: ByteArray? = null,
        digest: ByteArray? = null,
        localFile: String? = null,
        sourceUri: String? = null,
        transferState: String = "REMOTE",
        transferredBytes: Long = 0,
        uploadUrl: String? = null,
        uploadedAt: Long? = null,
        peerFetchState: String? = null,
    ) = AttachmentEntity(
        id = id,
        messageId = messageId,
        conversationId = CONVERSATION_ID,
        messageTimestamp = 1_000,
        itemIndex = itemIndex,
        kind = kind,
        mediaType = "image/jpeg",
        sniffedType = "image/jpeg",
        filename = filename,
        size = 1_000,
        paddedSize = 1_024,
        width = 640,
        height = 480,
        durationMs = null,
        blobId = blobId,
        blobKey = blobKey,
        digest = digest,
        localFile = localFile,
        sourceUri = sourceUri,
        transferState = transferState,
        transferredBytes = transferredBytes,
        uploadUrl = uploadUrl,
        uploadedAt = uploadedAt,
        peerFetchState = peerFetchState,
    )

    private companion object {
        const val CONVERSATION_ID = "conversation-1"
        const val MESSAGE_ID = "message-1"
    }
}

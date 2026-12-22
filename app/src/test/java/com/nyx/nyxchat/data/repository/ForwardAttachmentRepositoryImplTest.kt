package com.nyx.nyxchat.data.repository

import androidx.room.Room
import com.nyx.nyxchat.data.attachments.AttachmentFileStore
import com.nyx.nyxchat.data.attachments.transfer.InlineTransactionRunner
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.AttachmentEntity
import com.nyx.nyxchat.data.local.database.entity.AttachmentPreviewEntity
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.Executor

/**
 * The attachment message a forward makes ([ForwardAttachmentRepositoryImpl]) over a real in-memory
 * database and real files: new rows and a copy of each item's file, a fresh message that holds
 * nothing of the source but the copy and the key it is read under, and no copy left behind when
 * nothing is stored.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class ForwardAttachmentRepositoryImplTest {

    @get:Rule
    val folder = TemporaryFolder()

    private companion object {
        const val SOURCE_CONVERSATION = "source-chat"
        const val TARGET = "target-chat"
        const val OUR = "did:key:zOur"
        const val NOW = 1_800_000_000_000L
        val KEY = ByteArray(32) { (it + 1).toByte() }
        val DIGEST = ByteArray(32) { (it + 50).toByte() }
    }

    private lateinit var database: TestAppDatabase
    private lateinit var attachmentsDir: File
    private lateinit var files: AttachmentFileStore
    private var transaction: DatabaseTransactionRunner = InlineTransactionRunner
    private val repository get() = ForwardAttachmentRepositoryImpl(database.messageDao(), database.conversationDao(), database.attachmentDao(), transaction, files)

    @Before
    fun setUp() = runTest {
        val direct = Executor { it.run() }
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(direct)
            .setTransactionExecutor(direct)
            .build()
        val noBackup = folder.newFolder("noBackup")
        attachmentsDir = File(noBackup, "attachments").apply { mkdirs() }
        files = AttachmentFileStore({ emptyList() }, Dispatchers.Unconfined, { noBackup })
        database.conversationDao().insertConversation(conversation(SOURCE_CONVERSATION))
        database.conversationDao().insertConversation(conversation(TARGET, disappearSecs = 3_600))
        database.messageDao().insertNewMessage(source("src", "wire-src", MessageType.IMAGE))
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun conversation(id: String, disappearSecs: Int = 0) = ConversationEntity(
        id = id,
        displayName = null,
        participants = "[]",
        timestamp = 0,
        type = ConversationType.DIRECT.name,
        status = ConversationStatus.ACTIVE.name,
        disappearSecs = disappearSecs,
        disappearRev = if (disappearSecs > 0) 1 else 0,
    )

    private fun source(id: String, wireId: String, type: MessageType) = MessageEntity(
        id = id,
        wireId = wireId,
        conversationId = SOURCE_CONVERSATION,
        senderId = "did:key:zPeer",
        content = "caption",
        timestamp = NOW,
        status = MessageStatus.DELIVERED.name,
        type = type.name,
    )

    private suspend fun item(
        messageId: String,
        index: Int,
        file: String? = "src-$index.nyxb",
        content: ByteArray? = "ciphertext $index".toByteArray(),
        digest: ByteArray? = DIGEST,
        key: ByteArray? = KEY,
        blobId: String? = "blob-$index",
    ) {
        if (file != null && content != null) File(attachmentsDir, file).writeBytes(content)
        val message = checkNotNull(database.messageDao().getMessageById(messageId)) { "message $messageId is stored first" }
        database.attachmentDao().insertAttachments(
            listOf(
                AttachmentEntity(
                    id = "att-$messageId-$index",
                    messageId = messageId,
                    conversationId = message.conversationId,
                    messageTimestamp = message.timestamp,
                    itemIndex = index,
                    kind = "IMAGE",
                    mediaType = "image/jpeg",
                    filename = "photo.jpg",
                    size = 100,
                    paddedSize = 128,
                    width = 640,
                    height = 480,
                    blobId = blobId,
                    blobKey = key,
                    digest = digest,
                    localFile = file,
                    transferState = TransferState.AVAILABLE.name,
                ),
            ),
        )
    }

    private fun draft(id: String = "new-1") = Message(
        id = id,
        conversationId = TARGET,
        senderId = OUR,
        content = "caption",
        timestamp = NOW + 5,
        status = MessageStatus.SENDING,
        type = MessageType.IMAGE,
    )

    private suspend fun items(messageId: String): List<AttachmentEntity> = database.attachmentDao().getAttachmentsForMessage(messageId)

    private fun filesOnDisk() = attachmentsDir.listFiles().orEmpty().map { it.name }.toSet()

    @Test
    fun `should write a SENDING message in the target chat with the target's lifetime`() = runTest {
        item("src", 0)

        val stored = repository.createForward(draft(), "src")

        assertNotNull(stored)
        val row = database.messageDao().getMessageById("new-1")!!
        assertEquals(TARGET, row.conversationId)
        assertEquals(OUR, row.senderId)
        assertEquals("new-1", row.wireId)
        assertEquals(MessageStatus.SENDING.name, row.status)
        assertEquals("the lifetime of the chat it goes to", 3_600, row.ttlSecs)
        assertFalse(row.viewOnce)
        assertNull(row.replyToMessageId)
        assertEquals(NOW + 5, database.conversationDao().getConversationById(TARGET)!!.timestamp)
    }

    @Test
    fun `should file each item under the new message's conversation and time`() = runTest {
        item("src", 0)
        item("src", 1)

        repository.createForward(draft(), "src")

        val made = items("new-1")
        assertEquals(listOf(TARGET, TARGET), made.map { it.conversationId })
        assertEquals(listOf(NOW + 5, NOW + 5), made.map { it.messageTimestamp })
    }

    @Test
    fun `should write each item PREPARING from a copy of the source's file, under the key that reads it`() = runTest {
        item("src", 0)
        item("src", 1)

        repository.createForward(draft(), "src")

        val made = items("new-1")
        assertEquals(listOf(0, 1), made.map { it.itemIndex })
        assertEquals(listOf(TransferState.PREPARING.name, TransferState.PREPARING.name), made.map { it.transferState })
        for ((index, row) in made.withIndex()) {
            assertTrue("the source is a file name of this device", AttachmentFileStore.isLocalFileName(row.sourceUri!!))
            assertNotEquals("src-$index.nyxb", row.sourceUri)
            assertEquals("ciphertext $index", File(attachmentsDir, row.sourceUri!!).readText())
            assertArrayEquals(KEY, row.blobKey)
            assertNull("no digest: the copy is encrypted again", row.digest)
            assertNull("no blob of the source", row.blobId)
            assertNull(row.localFile)
            assertNull(row.uploadUrl)
            assertEquals(128L, row.paddedSize)
            assertEquals(100L, row.size)
            assertEquals("photo.jpg", row.filename)
            assertEquals(640, row.width)
        }
    }

    @Test
    fun `should leave the source message, its rows and its files as they were`() = runTest {
        item("src", 0)
        val before = items("src")

        repository.createForward(draft(), "src")

        assertEquals(before, items("src"))
        assertEquals("ciphertext 0", File(attachmentsDir, "src-0.nyxb").readText())
        assertEquals(MessageStatus.DELIVERED.name, database.messageDao().getMessageById("src")!!.status)
    }

    @Test
    fun `should make a new copy for each forward`() = runTest {
        item("src", 0)

        repository.createForward(draft("new-1"), "src")
        repository.createForward(draft("new-2"), "src")

        assertNotEquals(items("new-1").single().sourceUri, items("new-2").single().sourceUri)
        assertEquals(3, filesOnDisk().size)
    }

    @Test
    fun `should copy the preview of an item`() = runTest {
        item("src", 0)
        database.attachmentDao().insertPreview(AttachmentPreviewEntity(attachmentId = "att-src-0", waveform = byteArrayOf(1, 2, 3)))

        repository.createForward(draft(), "src")

        val preview = database.attachmentDao().getPreview(items("new-1").single().id)
        assertArrayEquals(byteArrayOf(1, 2, 3), preview!!.waveform)
    }

    @Test
    fun `should give nothing back for a message with no item`() = runTest {
        assertNull(repository.createForward(draft(), "src"))
        assertNull(database.messageDao().getMessageById("new-1"))
    }

    @Test
    fun `should store nothing and leave no copy when an item's file is gone`() = runTest {
        item("src", 0)
        item("src", 1, file = "src-1.nyxb", content = null)

        assertNull(repository.createForward(draft(), "src"))

        assertNull(database.messageDao().getMessageById("new-1"))
        assertEquals("only the source's file is left", setOf("src-0.nyxb"), filesOnDisk())
    }

    @Test
    fun `should refuse an item with no key or digest or file name`() = runTest {
        item("src", 0, digest = null)
        assertNull(repository.createForward(draft("a"), "src"))
        database.attachmentDao().deleteForMessage("src")

        item("src", 0, key = null)
        assertNull(repository.createForward(draft("b"), "src"))
        database.attachmentDao().deleteForMessage("src")

        item("src", 0, file = null)
        assertNull(repository.createForward(draft("c"), "src"))
    }

    @Test
    fun `should leave no copy when the transaction fails`() = runTest {
        item("src", 0)
        transaction = object : DatabaseTransactionRunner {
            override suspend fun <R> invoke(block: suspend () -> R): R = throw IllegalStateException("disk full")
        }

        assertThrows(IllegalStateException::class.java) { kotlinx.coroutines.runBlocking { repository.createForward(draft(), "src") } }

        assertEquals(setOf("src-0.nyxb"), filesOnDisk())
    }

    @Test
    fun `should say whether the items can be copied`() = runTest {
        assertTrue("a message with no item forwards as text", repository.isForwardable("src"))
        item("src", 0)
        assertTrue(repository.isForwardable("src"))
        File(attachmentsDir, "src-0.nyxb").delete()
        assertFalse(repository.isForwardable("src"))
    }

    @Test
    fun `should not take the lifetime into a chat that has none`() = runTest {
        item("src", 0)
        database.conversationDao().insertConversation(conversation("plain"))

        repository.createForward(draft().copy(conversationId = "plain"), "src")

        assertNull(database.messageDao().getMessageById("new-1")!!.ttlSecs)
    }
}

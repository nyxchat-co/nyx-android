package com.nyx.nyxchat.data.attachments.transfer

import androidx.room.Room
import com.nyx.nyxchat.data.attachments.AttachmentFileStore
import com.nyx.nyxchat.data.attachments.crypto.BlobCipher
import com.nyx.nyxchat.data.attachments.crypto.NyxBlob
import com.nyx.nyxchat.data.attachments.media.FakeVideoTranscoder
import com.nyx.nyxchat.data.attachments.media.ImageReencoder
import com.nyx.nyxchat.data.attachments.media.Thumbnailer
import com.nyx.nyxchat.data.attachments.transfer.testConversation
import com.nyx.nyxchat.data.attachments.transfer.testMessage
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.AttachmentEntity
import com.nyx.nyxchat.domain.attachment.model.TransferState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import kotlin.random.Random

/**
 * Step 2 of the send pipeline for a plain file (`docs/protocols/attachments.md`, "On the device"): the source is streamed
 * into `nyx-blob-1` and written to the item's file, and the row becomes `ENCRYPTED` with what the
 * descriptor needs, its source cleared.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class ItemPreparerTest {

    private companion object {
        const val MESSAGE_ID = "message-1"
        const val ITEM_ID = "item-1"
        const val SOURCE = "content://com.example.documents/document/42"
        const val COPY = "copy.nyxb"
    }

    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var database: TestAppDatabase
    private lateinit var store: TransferStore
    private val sources = FakeAttachmentSources()
    private val transcoder = FakeVideoTranscoder()
    private val cipher = BlobCipher()
    private lateinit var noBackupDir: File
    private var usable = true

    @Before
    fun setUp() = runTest {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        store = TransferStore(database.attachmentDao(), database.messageDao(), database.transactionRunner())
        noBackupDir = folder.newFolder("no_backup")
        database.conversationDao().insertConversation(testConversation())
        database.messageDao().insertMessage(testMessage(MESSAGE_ID))
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun TestScope.preparer(draws: Boolean = false): ItemPreparer {
        val files = AttachmentFileStore({ emptyList() }, StandardTestDispatcher(testScheduler), { noBackupDir })
        return ItemPreparer(store, sources, files, cipher, ImageReencoder(), Thumbnailer(), transcoder, { usable }, FixedMediaQuality(), StandardTestDispatcher(testScheduler), { draws }, LargestClass)
    }

    /** Draws the largest class on offer, so the draw shows. */
    private object LargestClass : kotlin.random.Random() {
        override fun nextBits(bitCount: Int): Int = 0
        override fun nextInt(until: Int): Int = until - 1
    }

    @Test
    fun `should encrypt a plain file into its own file and store what the descriptor needs`() = runTest {
        // Given - a two-chunk PDF
        val content = "%PDF-1.7\n".toByteArray() + Random(1).nextBytes(70_000 - 9)
        sources.add(SOURCE, content)
        val row = testItem(ITEM_ID, MESSAGE_ID, TransferState.PREPARING, size = content.size.toLong(), sourceUri = SOURCE)
        database.attachmentDao().insertAttachments(listOf(row))

        // When
        val outcome = preparer().prepare(row)

        // Then - the row
        val stored = database.attachmentDao().getAttachment(ITEM_ID)!!
        assertTrue(outcome is PrepareOutcome.Prepared)
        assertEquals(stored, (outcome as PrepareOutcome.Prepared).item)
        assertEquals(TransferState.ENCRYPTED.name, stored.transferState)
        assertEquals(70_000L, stored.size)
        assertEquals(81_920L, stored.paddedSize)
        assertNull("the source is cleared once encrypted", stored.sourceUri)
        assertEquals(listOf(SOURCE), sources.released)
        assertEquals(NyxBlob.KEY_SIZE, stored.blobKey!!.size)
        assertEquals("application/pdf", stored.sniffedType)
        assertEquals(0L, stored.transferredBytes)

        // ...and the file: the object as it goes on the wire, named by a local id, its digest stored
        val file = File(File(noBackupDir, "attachments"), stored.localFile!!)
        assertTrue(stored.localFile!!.endsWith(".nyxb"))
        assertEquals(NyxBlob.ciphertextSize(stored.paddedSize), file.length())
        assertArrayEquals(MessageDigest.getInstance("SHA-256").digest(file.readBytes()), stored.digest)
        val decrypted = ByteArrayOutputStream()
        file.inputStream().use { cipher.decrypt(it, decrypted, stored.blobKey!!, stored.size, stored.paddedSize, stored.digest!!) }
        assertArrayEquals(content, decrypted.toByteArray())
    }

    @Test
    fun `should count the size itself when the provider does not report one`() = runTest {
        // Given
        val content = Random(2).nextBytes(1_000)
        sources.add(SOURCE, content, reportSize = false)
        val row = testItem(ITEM_ID, MESSAGE_ID, TransferState.PREPARING, sourceUri = SOURCE)
        database.attachmentDao().insertAttachments(listOf(row))

        // When
        val outcome = preparer().prepare(row)

        // Then
        val stored = (outcome as PrepareOutcome.Prepared).item
        assertEquals(1_000L, stored.size)
        assertEquals(65_536L, stored.paddedSize)
    }

    @Test
    fun `should fail for good, leaving no file, when the source's grant is gone`() = runTest {
        // Given - the grant went with the process that picked the file
        sources.add(SOURCE, ByteArray(10))
        sources.granted.clear()
        val row = testItem(ITEM_ID, MESSAGE_ID, TransferState.PREPARING, size = 10, sourceUri = SOURCE)
        database.attachmentDao().insertAttachments(listOf(row))

        // When
        val outcome = preparer().prepare(row)

        // Then
        assertEquals(PrepareOutcome.Failed(SendFailure.SOURCE_GONE), outcome)
        assertFalse(File(noBackupDir, "attachments").listFiles().orEmpty().isNotEmpty())
        assertNull(database.attachmentDao().getAttachment(ITEM_ID)!!.blobKey)
    }

    @Test
    fun `should refuse a file over 100 MiB before reading it`() = runTest {
        // Given - the provider reports more than the largest padded size
        sources.add(SOURCE, ByteArray(1))
        sources.descriptions[SOURCE] = com.nyx.nyxchat.data.attachments.SourceDescription("big.bin", "application/octet-stream", NyxBlob.MAX_PADDED_SIZE + 1)
        val row = testItem(ITEM_ID, MESSAGE_ID, TransferState.PREPARING, sourceUri = SOURCE)
        database.attachmentDao().insertAttachments(listOf(row))

        // When
        val outcome = preparer().prepare(row)

        // Then
        assertEquals(PrepareOutcome.Failed(SendFailure.TOO_LARGE), outcome)
    }

    @Test
    fun `should name the item's file in its row before writing it`() = runTest {
        // Given - a source whose read fails after the file was named
        sources.add(SOURCE, ByteArray(100))
        sources.descriptions[SOURCE] = com.nyx.nyxchat.data.attachments.SourceDescription("short.bin", "application/octet-stream", 200)
        val row = testItem(ITEM_ID, MESSAGE_ID, TransferState.PREPARING, sourceUri = SOURCE)
        database.attachmentDao().insertAttachments(listOf(row))

        // When - the content is shorter than the provider said
        val outcome = preparer().prepare(row)

        // Then - a failure that leaves no partial object, and a row that never names a file it lacks
        assertNotNull(outcome as? PrepareOutcome.Failed)
        assertTrue(File(noBackupDir, "attachments").listFiles().orEmpty().isEmpty())
        assertNull(database.attachmentDao().getAttachment(ITEM_ID)!!.localFile)
    }

    @Test
    fun `should stop reading the source as soon as the pass is cancelled, leaving no partial file`() = runTest {
        // Given - a large file from a slow provider, and the app lock landing on its third read
        sources.add(SOURCE, Random(3).nextBytes(500_000))
        lateinit var preparation: Deferred<PrepareOutcome>
        lateinit var counted: CountingInputStream
        sources.onOpen = { _, stream ->
            CountingInputStream(stream) { reads -> if (reads == 3) preparation.cancel() }.also { counted = it }
        }
        val row = testItem(ITEM_ID, MESSAGE_ID, TransferState.PREPARING, size = 500_000, sourceUri = SOURCE)
        database.attachmentDao().insertAttachments(listOf(row))

        // When
        val preparer = preparer()
        preparation = async { preparer.prepare(row) }
        val cancelled = runCatching { preparation.await() }.exceptionOrNull()

        // Then - not one more read of the source, and nothing of the item left on disk
        assertTrue("cancelled, not $cancelled", cancelled is CancellationException)
        assertEquals(3, counted.reads)
        assertTrue(File(noBackupDir, "attachments").listFiles().orEmpty().isEmpty())
        assertEquals(TransferState.PREPARING.name, database.attachmentDao().getAttachment(ITEM_ID)!!.transferState)
    }

    @Test
    fun `should stop reading the source once the session is no longer usable`() = runTest {
        // Given - a logout, or the lock deadline, on the second read
        sources.add(SOURCE, Random(4).nextBytes(500_000))
        lateinit var counted: CountingInputStream
        sources.onOpen = { _, stream ->
            CountingInputStream(stream) { reads -> if (reads == 2) usable = false }.also { counted = it }
        }
        val row = testItem(ITEM_ID, MESSAGE_ID, TransferState.PREPARING, size = 500_000, sourceUri = SOURCE)
        database.attachmentDao().insertAttachments(listOf(row))

        // When
        val stopped = runCatching { preparer().prepare(row) }.exceptionOrNull()

        // Then
        assertTrue("stopped, not $stopped", stopped is CancellationException)
        assertEquals(2, counted.reads)
        assertTrue(File(noBackupDir, "attachments").listFiles().orEmpty().isEmpty())
        assertNull(database.attachmentDao().getAttachment(ITEM_ID)!!.blobKey)
    }

    @Test
    fun `should fail for good, leaving no file, when the provider throws something other than an IO error`() = runTest {
        // Given - a document that is online only
        sources.add(SOURCE, ByteArray(10))
        sources.onOpen = { _, _ -> throw IllegalStateException("online only") }
        val row = testItem(ITEM_ID, MESSAGE_ID, TransferState.PREPARING, size = 10, sourceUri = SOURCE)
        database.attachmentDao().insertAttachments(listOf(row))

        // When
        val outcome = preparer().prepare(row)

        // Then - not tried again on every pass
        assertEquals(PrepareOutcome.Failed(SendFailure.PREPARE_FAILED), outcome)
        assertTrue(File(noBackupDir, "attachments").listFiles().orEmpty().isEmpty())
        assertNull(database.attachmentDao().getAttachment(ITEM_ID)!!.localFile)
    }

    @Test
    fun `should not bring back an item a permanent failure moved while it was being encrypted`() = runTest {
        // Given - another item of the message fails for good while this one is read
        sources.add(SOURCE, Random(5).nextBytes(100_000))
        sources.onOpen = { _, stream ->
            CountingInputStream(stream) { reads -> if (reads == 1) runBlocking { store.failMessage(MESSAGE_ID) } }
        }
        val row = testItem(ITEM_ID, MESSAGE_ID, TransferState.PREPARING, size = 100_000, sourceUri = SOURCE)
        database.attachmentDao().insertAttachments(listOf(row))

        // When
        val outcome = preparer().prepare(row)

        // Then - the late ENCRYPTED was not written over FAILED, and its file went with it
        assertEquals(PrepareOutcome.Failed(SendFailure.PREPARE_FAILED), outcome)
        val stored = database.attachmentDao().getAttachment(ITEM_ID)!!
        assertEquals(TransferState.FAILED.name, stored.transferState)
        assertNull(stored.blobKey)
        assertEquals(SOURCE, stored.sourceUri)
        assertTrue(File(noBackupDir, "attachments").listFiles().orEmpty().isEmpty())
    }

    // the padding class of copies

    private suspend fun picked(id: String, messageId: String, content: ByteArray): AttachmentEntity {
        sources.add(SOURCE, content)
        val row = testItem(id, messageId, TransferState.PREPARING, size = content.size.toLong(), sourceUri = SOURCE)
        database.attachmentDao().insertAttachments(listOf(row))
        return row
    }

    @Test
    fun `should draw a larger class at Maximum for a file that goes to several chats, and for no other`() = runTest {
        // Given - one pick in two chats, each with an item still to read it
        val content = Random(8).nextBytes(150_000)
        database.conversationDao().insertConversation(testConversation(id = "second-chat"))
        database.messageDao().insertMessage(testMessage("second-message", conversationId = "second-chat"))
        val first = picked(ITEM_ID, MESSAGE_ID, content)
        picked("second-item", "second-message", content)

        // When
        val shared = (preparer(draws = true).prepare(first) as PrepareOutcome.Prepared).item

        // Then - two classes above its own of 163 840, and still the same file
        assertEquals(229_376L, shared.paddedSize)
        val file = File(File(noBackupDir, "attachments"), shared.localFile!!)
        val decrypted = ByteArrayOutputStream()
        file.inputStream().use { cipher.decrypt(it, decrypted, shared.blobKey!!, shared.size, shared.paddedSize, shared.digest!!) }
        assertArrayEquals(content, decrypted.toByteArray())
    }

    @Test
    fun `should keep the class of its size for a file that goes to one chat`() = runTest {
        val row = picked(ITEM_ID, MESSAGE_ID, Random(9).nextBytes(150_000))

        val alone = (preparer(draws = true).prepare(row) as PrepareOutcome.Prepared).item

        assertEquals(163_840L, alone.paddedSize)
    }

    @Test
    fun `should draw for a photo encrypted again from this device's copy, keeping one that downloads by itself small enough to`() = runTest {
        val row = ownCopyItem()

        val again = (preparer(draws = true).prepare(row) as PrepareOutcome.Prepared).item

        assertEquals(229_376L, again.paddedSize)
    }

    // this device's own copy

    private val copyContent = Random(6).nextBytes(150_000)
    private val copy = sealObject(copyContent, key = ByteArray(32) { 4 })

    /** An item of a message sent again past its window: `PREPARING` from this device's copy, `copy.nyxb`, under its key. */
    private suspend fun ownCopyItem(kind: String = "IMAGE", key: ByteArray = copy.key, onDisk: Boolean = true): AttachmentEntity {
        if (onDisk) File(File(noBackupDir, "attachments").apply { mkdirs() }, COPY).writeBytes(copy.bytes)
        val row = testItem(ITEM_ID, MESSAGE_ID, TransferState.PREPARING, size = copy.size, paddedSize = copy.paddedSize, sourceUri = COPY, blobKey = key).copy(kind = kind)
        database.attachmentDao().insertAttachments(listOf(row))
        return row
    }

    @Test
    fun `should encrypt this device's own copy again under a fresh key, whatever its kind, and then delete the copy`() = runTest {
        // Given - a photo, re-encoded before it was first encrypted
        val row = ownCopyItem()

        // When
        val outcome = preparer().prepare(row)

        // Then - ENCRYPTED into a file of its own, under a new key, with a new digest
        val stored = database.attachmentDao().getAttachment(ITEM_ID)!!
        assertEquals(stored, (outcome as PrepareOutcome.Prepared).item)
        assertEquals(TransferState.ENCRYPTED.name, stored.transferState)
        assertNull(stored.sourceUri)
        assertTrue(stored.localFile != COPY)
        assertFalse(copy.key.contentEquals(stored.blobKey))
        assertFalse(copy.digest.contentEquals(stored.digest))
        assertEquals(copy.size, stored.size)
        val file = File(File(noBackupDir, "attachments"), stored.localFile!!)
        assertArrayEquals(MessageDigest.getInstance("SHA-256").digest(file.readBytes()), stored.digest)
        val decrypted = ByteArrayOutputStream()
        file.inputStream().use { cipher.decrypt(it, decrypted, stored.blobKey!!, stored.size, stored.paddedSize, stored.digest!!) }
        assertArrayEquals(copyContent, decrypted.toByteArray())
        // ...the copy deleted, and no grant to give back
        assertFalse(File(File(noBackupDir, "attachments"), COPY).exists())
        assertEquals(emptyList<String>(), sources.released)
    }

    @Test
    fun `should fail for good when the copy does not open under its key, keeping the copy for another try`() = runTest {
        // Given
        val row = ownCopyItem(key = ByteArray(32) { 5 })

        // When
        val outcome = preparer().prepare(row)

        // Then - no new file, and the row still names its copy and key
        assertEquals(PrepareOutcome.Failed(SendFailure.LOCAL_FILE), outcome)
        assertEquals(listOf(COPY), File(noBackupDir, "attachments").list().orEmpty().toList())
        val stored = database.attachmentDao().getAttachment(ITEM_ID)!!
        assertEquals(TransferState.PREPARING.name, stored.transferState)
        assertNull(stored.localFile)
        assertEquals(COPY, stored.sourceUri)
    }

    @Test
    fun `should fail as source gone when the copy is no longer on disk`() = runTest {
        // Given
        val row = ownCopyItem(onDisk = false)

        // When
        val outcome = preparer().prepare(row)

        // Then
        assertEquals(PrepareOutcome.Failed(SendFailure.SOURCE_GONE), outcome)
        assertTrue(File(noBackupDir, "attachments").listFiles().orEmpty().isEmpty())
    }
}

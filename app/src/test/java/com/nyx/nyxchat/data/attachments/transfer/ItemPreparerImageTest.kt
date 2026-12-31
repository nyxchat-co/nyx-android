package com.nyx.nyxchat.data.attachments.transfer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Build
import androidx.room.Room
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.data.attachments.AttachmentFileStore
import com.nyx.nyxchat.data.attachments.crypto.BlobBuckets
import com.nyx.nyxchat.data.attachments.crypto.BlobCipher
import com.nyx.nyxchat.data.attachments.crypto.MediaSniffer
import com.nyx.nyxchat.data.attachments.crypto.TestJpeg
import com.nyx.nyxchat.data.attachments.media.AnimatedImageSanitizer
import com.nyx.nyxchat.data.attachments.media.BitmapEncoder
import com.nyx.nyxchat.data.attachments.media.ContainerMetadataGuard
import com.nyx.nyxchat.data.attachments.media.FakeVideoTranscoder
import com.nyx.nyxchat.data.attachments.media.GuardResult
import com.nyx.nyxchat.data.attachments.media.ImageGeometry
import com.nyx.nyxchat.data.attachments.media.ImageReencoder
import com.nyx.nyxchat.data.attachments.media.PhotoSizing
import com.nyx.nyxchat.data.attachments.media.ReencodeOutcome
import com.nyx.nyxchat.data.attachments.media.TestImages
import com.nyx.nyxchat.data.attachments.media.Thumbnailer
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.AttachmentEntity
import com.nyx.nyxchat.domain.attachment.AnimatedImageTypes
import com.nyx.nyxchat.domain.attachment.model.MediaQuality
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.MessageType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.security.MessageDigest
import kotlin.random.Random

/**
 * Step 2 of the send pipeline for a picked photo (`docs/protocols/attachments.md`, "On the device"): the source is
 * re-encoded in memory, checked by the guard, given a thumbnail and its dimensions, and only the
 * re-encoded bytes are encrypted into the item's file; no plaintext of it is ever written,
 * `tmp/` included. What the reencoder refuses, a pick that is not a still image or is animated
 * included, fails and stays an image item: it is never sent as a file with its own bytes. This
 * device's own copy of a photo is encrypted as it is.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ItemPreparerImageTest {

    private companion object {
        const val MESSAGE_ID = "message-1"
        const val ITEM_ID = "item-1"
        const val SOURCE = "content://media/picker/0/com.android.providers.media.photopicker/media/1000012345"
        const val COPY = "copy.nyxb"
        const val WHISTLE_ID = "whistle-1"
        const val WHISTLE_MESSAGE_ID = "whistle-message-1"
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

    /** A photo as a camera writes it: 64 x 48 stored, shown turned 90° clockwise, with EXIF, GPS, XMP and a comment. */
    private val cameraPhoto = TestImages.cameraJpeg(TestImages.cornered(64, 48, Color.BLUE, Color.RED), TestImages.ORIENTATION_ROTATE_90)

    @Before
    fun setUp() = runTest {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        store = TransferStore(database.attachmentDao(), database.messageDao(), database.transactionRunner())
        noBackupDir = folder.newFolder("no_backup")
        database.conversationDao().insertConversation(testConversation())
        database.messageDao().insertMessage(testMessage(MESSAGE_ID).copy(type = MessageType.IMAGE.name))
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun TestScope.preparer(reencoder: ImageReencoder = ImageReencoder(), mediaQuality: FixedMediaQuality = FixedMediaQuality()): ItemPreparer {
        val files = AttachmentFileStore({ emptyList() }, StandardTestDispatcher(testScheduler), { noBackupDir })
        return ItemPreparer(store, sources, files, cipher, reencoder, Thumbnailer(), transcoder, { usable }, mediaQuality, StandardTestDispatcher(testScheduler))
    }

    /** A `PREPARING` image row as the composer stores a picked photo: the provider's type and size, no name. */
    private suspend fun pickedPhoto(bytes: ByteArray, mediaType: String = "image/jpeg", name: String = "1000012345.jpg"): AttachmentEntity {
        sources.add(SOURCE, bytes, mediaType = mediaType, name = name)
        val row = testItem(ITEM_ID, MESSAGE_ID, TransferState.PREPARING, size = bytes.size.toLong(), sourceUri = SOURCE)
            .copy(kind = "IMAGE", mediaType = mediaType, filename = null)
        database.attachmentDao().insertAttachments(listOf(row))
        return row
    }

    /** Every file under `noBackupFilesDir`, by its path there. */
    private fun filesOnDisk() = noBackupDir.walkTopDown().filter { it.isFile }.map { it.relativeTo(noBackupDir).path }.toList()

    private fun assertNoTmp() = assertFalse("tmp/ was created", File(noBackupDir, "tmp").exists())

    private fun decrypt(item: AttachmentEntity): ByteArray {
        val output = ByteArrayOutputStream()
        File(File(noBackupDir, "attachments"), item.localFile!!).inputStream().use { cipher.decrypt(it, output, item.blobKey!!, item.size, item.paddedSize, item.digest!!) }
        return output.toByteArray()
    }

    /** What [reencoder] makes of [source] on its own: the bytes the item's blob must hold. */
    private fun reencoded(reencoder: ImageReencoder, source: ByteArray): ByteArray = (reencoder.reencode(ByteArrayInputStream(source), source.size.toLong()) as ReencodeOutcome.Reencoded)
        .use { it.encoded.inputStream().readBytes() }

    /** A picked photo the preparer refused: still an image item as the composer stored it, nothing encrypted, kept or released. */
    private suspend fun assertRefusedAsPhoto(outcome: PrepareOutcome, failure: SendFailure = SendFailure.PREPARE_FAILED) {
        assertEquals(PrepareOutcome.Failed(failure), outcome)
        val stored = database.attachmentDao().getAttachment(ITEM_ID)!!
        assertEquals("IMAGE", stored.kind)
        assertNull(stored.filename)
        assertEquals(TransferState.PREPARING.name, stored.transferState)
        assertNull(stored.localFile)
        assertNull(stored.blobKey)
        assertEquals(SOURCE, stored.sourceUri)
        assertEquals(emptyList<String>(), sources.released)
        assertNull(database.attachmentDao().getPreview(ITEM_ID))
        assertEquals(MessageType.IMAGE.name, database.messageDao().getMessageById(MESSAGE_ID)!!.type)
        assertEquals(emptyList<String>(), filesOnDisk())
        assertNoTmp()
    }

    @Test
    fun `should give a second chat of a share the photo as the first prepared it, size and thumbnail included`() = runTest {
        // Given - one photo picked for two chats
        database.conversationDao().insertConversation(testConversation(id = "chat-2"))
        database.messageDao().insertMessage(testMessage("message-2", conversationId = "chat-2").copy(type = MessageType.IMAGE.name))
        val row = pickedPhoto(cameraPhoto)
        val other = row.copy(id = "item-2", messageId = "message-2", conversationId = "chat-2")
        database.attachmentDao().insertAttachments(listOf(other))

        // When - the source can be read for the first alone
        val first = (preparer().prepare(row) as PrepareOutcome.Prepared).item
        sources.granted.clear()
        val second = (preparer().prepare(other) as PrepareOutcome.Prepared).item

        // Then
        assertEquals(Triple(first.width, first.height, first.mediaType), Triple(second.width, second.height, second.mediaType))
        assertArrayEquals(decrypt(first), decrypt(second))
        assertFalse(first.blobKey.contentEquals(second.blobKey))
        assertArrayEquals(database.attachmentDao().getPreview(ITEM_ID)!!.thumb, database.attachmentDao().getPreview("item-2")!!.thumb)
    }

    // a picked photo

    @Test
    fun `should encrypt only the re-encoded photo and store its dimensions and thumbnail`() = runTest {
        assertPhotoPrepared(ImageReencoder())
    }

    @Test
    fun `should prepare a photo the same way on API 26 through the decoder seam`() = runTest {
        assertPhotoPrepared(ImageReencoder(Build.VERSION_CODES.O, ImageReencoder.PLATFORM_ENCODER, PhotoSizing.MAX_SOURCE_BYTES, PhotoSizing.MAX_OUTPUT_BYTES))
    }

    @Test
    fun `should prepare a whistle thread's photo to the whistle geometry, with its thumbnail and guard as for any photo`() = runTest {
        // Given - the same camera photo, sent in a whistle thread
        database.conversationDao().insertConversation(testConversation(id = WHISTLE_ID, type = ConversationType.WHISTLE))
        database.messageDao().insertMessage(testMessage(WHISTLE_MESSAGE_ID, conversationId = WHISTLE_ID).copy(type = MessageType.IMAGE.name))
        sources.add(SOURCE, cameraPhoto, mediaType = "image/jpeg", name = "IMG_0042.jpg")
        val row = testItem(ITEM_ID, WHISTLE_MESSAGE_ID, TransferState.PREPARING, size = cameraPhoto.size.toLong(), sourceUri = SOURCE)
            .copy(kind = "IMAGE", mediaType = "image/jpeg", filename = null)
        database.attachmentDao().insertAttachments(listOf(row))

        // When
        val outcome = preparer().prepare(row)

        // Then - 1 536 x 2 048 as shown, in the row and in the blob
        val stored = (outcome as PrepareOutcome.Prepared).item
        assertEquals(1_536 to 2_048, stored.width to stored.height)
        val plaintext = decrypt(stored)
        val decoded = BitmapFactory.decodeByteArray(plaintext, 0, plaintext.size)
        assertEquals(1_536 to 2_048, decoded.width to decoded.height)
        assertEquals(GuardResult.Clean, ContainerMetadataGuard.checkImage(plaintext))
        // ...and its thumbnail made from it, within 128 px and 2 048 bytes
        val thumb = database.attachmentDao().getPreview(ITEM_ID)!!.thumb!!
        val frame = MediaSniffer.jpegFrame(thumb)!!
        assertTrue(thumb.size <= 2_048 && frame.baseline && frame.width == 96 && frame.height == 128)
    }

    private suspend fun TestScope.assertPhotoPrepared(reencoder: ImageReencoder) {
        // Given
        val row = pickedPhoto(cameraPhoto)

        // When
        val outcome = preparer(reencoder).prepare(row)

        // Then - the row: ENCRYPTED as the picture is shown, 48 x 64, its source cleared and its grant given back
        val stored = database.attachmentDao().getAttachment(ITEM_ID)!!
        assertEquals(stored, (outcome as PrepareOutcome.Prepared).item)
        assertEquals(TransferState.ENCRYPTED.name, stored.transferState)
        assertEquals("IMAGE", stored.kind)
        assertEquals("image/jpeg", stored.mediaType)
        assertEquals("image/jpeg", stored.sniffedType)
        assertEquals(48 to 64, stored.width to stored.height)
        assertNull(stored.sourceUri)
        assertEquals(listOf(SOURCE), sources.released)

        // ...the blob: exactly the re-encoded bytes, none of the camera's metadata
        val plaintext = decrypt(stored)
        assertArrayEquals(reencoded(reencoder, cameraPhoto), plaintext)
        assertEquals(plaintext.size.toLong(), stored.size)
        assertEquals(BlobBuckets.pad(stored.size), stored.paddedSize)
        assertArrayEquals(MessageDigest.getInstance("SHA-256").digest(File(File(noBackupDir, "attachments"), stored.localFile!!).readBytes()), stored.digest)
        assertEquals(GuardResult.Clean, ContainerMetadataGuard.checkImage(plaintext))
        val decoded = BitmapFactory.decodeByteArray(plaintext, 0, plaintext.size)
        assertEquals(48 to 64, decoded.width to decoded.height)

        // ...the thumbnail, in its own table
        val thumb = database.attachmentDao().getPreview(ITEM_ID)!!.thumb!!
        assertTrue(thumb.size <= 2_048)
        val frame = MediaSniffer.jpegFrame(thumb)!!
        assertTrue(frame.baseline && frame.width == 48 && frame.height == 64)

        // ...and no plaintext on disk: attachments/ holds only the ciphertext, and tmp/ never existed
        assertEquals(listOf("attachments/${stored.localFile}"), filesOnDisk())
        assertNoTmp()
    }

    @Test
    fun `should re-encode a still WebP picked as a photo into a JPEG, leaving its EXIF behind`() = runTest {
        // Given - a WebP whose EXIF chunk carries GPS and a comment, as an editor exports one
        val exifSegment = TestImages.exifSegment(1, TestImages.encode(TestImages.gradient(16, 12), Bitmap.CompressFormat.JPEG, 50))
        val webp = TestImages.webpWithExif(
            TestImages.encode(TestImages.cornered(64, 48, Color.BLUE, Color.RED), Bitmap.CompressFormat.WEBP_LOSSY, 95),
            64,
            48,
            exifSegment.copyOfRange(10, exifSegment.size),
        )
        val row = pickedPhoto(webp, mediaType = "image/webp", name = "edited.webp")

        // When
        val stored = (preparer().prepare(row) as PrepareOutcome.Prepared).item

        // Then - an image item of the re-encoded JPEG, with its thumbnail, and none of the EXIF
        assertEquals("IMAGE" to "image/jpeg", stored.kind to stored.mediaType)
        assertEquals("image/jpeg", stored.sniffedType)
        assertNull(stored.filename)
        assertEquals(64 to 48, stored.width to stored.height)
        val plaintext = decrypt(stored)
        assertArrayEquals(reencoded(ImageReencoder(), webp), plaintext)
        assertEquals(GuardResult.Clean, ContainerMetadataGuard.checkImage(plaintext))
        assertFalse(String(plaintext, Charsets.US_ASCII).contains(TestImages.USER_COMMENT))
        assertTrue(database.attachmentDao().getPreview(ITEM_ID)!!.thumb!!.isNotEmpty())
        assertEquals(listOf(SOURCE), sources.released)
        assertNoTmp()
    }

    @Test
    fun `should refuse a picked HEIC it cannot decode, never sending it as a file with its own bytes`() = runTest {
        // Given - an HEIC from the picker that no decoder reads (a real one is re-encoded: ImageReencoderDeviceTest)
        val heic = byteArrayOf(0, 0, 0, 0x18) + "ftypheic".toByteArray() + Random(1).nextBytes(5_000)
        val row = pickedPhoto(heic, mediaType = "image/heic", name = "20261005_143012.heic")

        // When
        val outcome = preparer().prepare(row)

        // Then
        assertRefusedAsPhoto(outcome)
    }

    @Test
    fun `should send an animated GIF picked as a photo as an animated image, rewritten without its comment`() = runTest {
        // Given - two frames and the comment extension TestImages.gif carries before the first
        val gif = TestImages.gif(16, 12, frames = 2)
        assertTrue(String(gif, Charsets.US_ASCII).contains(TestImages.USER_COMMENT))
        val row = pickedPhoto(gif, mediaType = "image/gif", name = "dance.gif")

        // When
        val stored = (preparer().prepare(row) as PrepareOutcome.Prepared).item

        // Then - an image item of the rewritten bytes, under the animated type
        assertEquals("IMAGE" to "image/gif", stored.kind to stored.mediaType)
        assertEquals("image/gif", stored.sniffedType)
        assertEquals(16 to 12, stored.width to stored.height)
        val plaintext = decrypt(stored)
        assertArrayEquals(AnimatedImageSanitizer.sanitize(gif)!!.bytes, plaintext)
        assertFalse(String(plaintext, Charsets.US_ASCII).contains(TestImages.USER_COMMENT))
        assertEquals(listOf(SOURCE), sources.released)
        assertNoTmp()
    }

    @Test
    fun `should send a still PNG over the animated cap as a still, not fail it as too large`() = runTest {
        // Given - a PNG with no acTL, padded by an ancillary chunk past the most an animated image may come to
        val png = TestImages.encode(TestImages.cornered(32, 24, Color.BLUE, Color.RED), Bitmap.CompressFormat.PNG)
        val oversize = TestImages.withChunkAfterIhdr(png, "tEXt", ByteArray(AnimatedImageTypes.MAX_BYTES + 1024))
        val row = pickedPhoto(oversize, mediaType = "image/png", name = "shot.png")

        // When
        val outcome = preparer().prepare(row)

        // Then
        val stored = (outcome as PrepareOutcome.Prepared).item
        assertTrue(stored.mediaType, stored.mediaType in setOf("image/jpeg", "image/png"))
    }

    @Test
    fun `should fail an animated GIF over the cap as too large rather than send it as a still`() = runTest {
        // Given - two frames, and a body that takes it past the most an animated image may come to
        val gif = TestImages.gif(16, 16, frames = 2)
        val padding = byteArrayOf(0x21, 0xFE.toByte(), 1, 0, 0)
        val oversize = gif.copyOf(gif.size - 1) + ByteArray(AnimatedImageTypes.MAX_BYTES) { padding[it % padding.size] } + byteArrayOf(0x3B)
        val row = pickedPhoto(oversize, mediaType = "image/gif", name = "dance.gif")

        // When
        val outcome = preparer().prepare(row)

        // Then
        assertRefusedAsPhoto(outcome, SendFailure.TOO_LARGE)
    }

    @Test
    fun `should never take the animated path for a GIF picked in a whistle thread, and refuse it as a photo`() = runTest {
        // Given - an animation, sent in a whistle thread
        database.conversationDao().insertConversation(testConversation(id = WHISTLE_ID, type = ConversationType.WHISTLE))
        database.messageDao().insertMessage(testMessage(WHISTLE_MESSAGE_ID, conversationId = WHISTLE_ID).copy(type = MessageType.IMAGE.name))
        val gif = TestImages.gif(16, 12, frames = 2)
        sources.add(SOURCE, gif, mediaType = "image/gif", name = "dance.gif")
        val row = testItem(ITEM_ID, WHISTLE_MESSAGE_ID, TransferState.PREPARING, size = gif.size.toLong(), sourceUri = SOURCE)
            .copy(kind = "IMAGE", mediaType = "image/gif", filename = null)
        database.attachmentDao().insertAttachments(listOf(row))

        // When
        val outcome = preparer().prepare(row)

        // Then - the still re-encoder refuses it, so it goes as a file and never as an animation
        assertRefusedAsPhoto(outcome)
    }

    @Test
    fun `should refuse a non-image picked as a photo rather than send it as a file`() = runTest {
        // Given
        val row = pickedPhoto("%PDF-1.7\n".toByteArray() + Random(3).nextBytes(2_000), mediaType = "image/jpeg", name = "scan.jpg")

        // When
        val outcome = preparer().prepare(row)

        // Then
        assertRefusedAsPhoto(outcome)
    }

    // no plaintext on disk

    @Test
    fun `should write nothing of a photo while it is encoded, and stop without a file when the lock comes after the last read`() = runTest {
        // Given - an encoder that lists the files on disk as it runs, and a lock right after the source's last read
        val onDiskWhileEncoding = mutableListOf<List<String>>()
        val watching = BitmapEncoder { bitmap, format, quality, output ->
            onDiskWhileEncoding += filesOnDisk()
            bitmap.compress(format, quality, output)
        }
        sources.onOpen = { _, stream -> LockingAtEnd(stream) { usable = false } }
        // Past the sniffer's head, so the end comes on the reencoder's last read, not inside the head
        val photo = TestImages.cameraJpeg(TestImages.noise(200, 150), TestImages.ORIENTATION_ROTATE_90)
        assertTrue(photo.size > 4 * MediaSniffer.HEAD_SIZE)
        val row = pickedPhoto(photo)

        // When
        val stopped = runCatching { preparer(ImageReencoder(Build.VERSION.SDK_INT, watching, PhotoSizing.MAX_SOURCE_BYTES, PhotoSizing.MAX_OUTPUT_BYTES)).prepare(row) }.exceptionOrNull()

        // Then - the photo was decoded and encoded after the lock, with nothing written while it was
        assertTrue("stopped, not $stopped", stopped is CancellationException)
        assertEquals(listOf(emptyList<String>()), onDiskWhileEncoding)
        // ...and nothing written since: no tmp/, no ciphertext, no key, no preview, the grant kept
        assertEquals(emptyList<String>(), filesOnDisk())
        assertNoTmp()
        val stored = database.attachmentDao().getAttachment(ITEM_ID)!!
        assertNull(stored.blobKey)
        assertEquals(TransferState.PREPARING.name, stored.transferState)
        assertNull(database.attachmentDao().getPreview(ITEM_ID))
        assertEquals(emptyList<String>(), sources.released)
    }

    @Test
    fun `should fail for good, leaving nothing on disk, when the photo's header names more than 100 MP`() = runTest {
        // Given - a header written byte by byte; no pixel data of that size exists
        val row = pickedPhoto(TestJpeg.header(10_001, 10_000))

        // When
        val outcome = preparer().prepare(row)

        // Then
        assertEquals(PrepareOutcome.Failed(SendFailure.PREPARE_FAILED), outcome)
        val stored = database.attachmentDao().getAttachment(ITEM_ID)!!
        assertEquals(TransferState.PREPARING.name, stored.transferState)
        assertNull(stored.localFile)
        assertEquals(SOURCE, stored.sourceUri)
        assertEquals(emptyList<String>(), sources.released)
        assertNull(database.attachmentDao().getPreview(ITEM_ID))
        assertEquals(emptyList<String>(), filesOnDisk())
        assertNoTmp()
    }

    @Test
    fun `should fail for good when the re-encoded photo carries metadata, sending nothing of it`() = runTest {
        // Given - an encoder that regressed into writing an APP1 segment
        val tagging = BitmapEncoder { bitmap, format, quality, output ->
            val plain = ByteArrayOutputStream().also { bitmap.compress(format, quality, it) }.toByteArray()
            output.write(TestImages.withSegmentAfterSoi(plain, TestImages.segment(0xE1, "Exif\u0000\u0000".toByteArray())))
            true
        }
        val reencoder = ImageReencoder(Build.VERSION.SDK_INT, tagging, PhotoSizing.MAX_SOURCE_BYTES, PhotoSizing.MAX_OUTPUT_BYTES)
        val row = pickedPhoto(cameraPhoto)

        // When
        val outcome = preparer(reencoder).prepare(row)

        // Then
        assertEquals(PrepareOutcome.Failed(SendFailure.PREPARE_FAILED), outcome)
        assertNull(database.attachmentDao().getAttachment(ITEM_ID)!!.blobKey)
        assertNull(database.attachmentDao().getPreview(ITEM_ID))
        assertEquals(emptyList<String>(), filesOnDisk())
        assertNoTmp()
    }

    @Test
    fun `should stop reading the photo once the session is no longer usable, leaving no plaintext behind`() = runTest {
        // Given - a photo of several reads, and a logout on the second
        val large = TestImages.encode(TestImages.noise(512, 512), Bitmap.CompressFormat.JPEG, 95)
        assertTrue(large.size > 200_000)
        lateinit var counted: CountingInputStream
        sources.onOpen = { _, stream -> CountingInputStream(stream) { reads -> if (reads == 2) usable = false }.also { counted = it } }
        val row = pickedPhoto(large)

        // When
        val stopped = runCatching { preparer().prepare(row) }.exceptionOrNull()

        // Then
        assertTrue("stopped, not $stopped", stopped is CancellationException)
        assertEquals(2, counted.reads)
        assertEquals(emptyList<String>(), filesOnDisk())
        assertNoTmp()
        assertNull(database.attachmentDao().getAttachment(ITEM_ID)!!.blobKey)
    }

    @Test
    fun `should write no preview for an item a permanent failure moved while it was prepared`() = runTest {
        // Given - another item of the message fails for good while this photo is read
        sources.onOpen = { _, stream -> CountingInputStream(stream) { reads -> if (reads == 1) runBlocking { store.failMessage(MESSAGE_ID) } } }
        val row = pickedPhoto(cameraPhoto)

        // When
        val outcome = preparer().prepare(row)

        // Then
        assertEquals(PrepareOutcome.Failed(SendFailure.PREPARE_FAILED), outcome)
        assertEquals(TransferState.FAILED.name, database.attachmentDao().getAttachment(ITEM_ID)!!.transferState)
        assertNull(database.attachmentDao().getPreview(ITEM_ID))
        assertEquals(emptyList<String>(), filesOnDisk())
        assertNoTmp()
    }

    // this device's own copy

    @Test
    fun `should encrypt this device's own copy of a photo as it is, without re-encoding it`() = runTest {
        // Given - the copy of a photo sent before, past its replay window; its bytes are output already
        val copy = sealObject(cameraPhoto, key = ByteArray(32) { 4 })
        File(File(noBackupDir, "attachments").apply { mkdirs() }, COPY).writeBytes(copy.bytes)
        val row = testItem(ITEM_ID, MESSAGE_ID, TransferState.PREPARING, size = copy.size, paddedSize = copy.paddedSize, sourceUri = COPY, blobKey = copy.key)
            .copy(kind = "IMAGE", mediaType = "image/jpeg", filename = null, width = 48, height = 64)
        database.attachmentDao().insertAttachments(listOf(row))

        // When
        val outcome = preparer().prepare(row)

        // Then - the same bytes under a new key, the kind and dimensions kept
        val stored = (outcome as PrepareOutcome.Prepared).item
        assertArrayEquals(cameraPhoto, decrypt(stored))
        assertFalse(copy.key.contentEquals(stored.blobKey))
        assertEquals("IMAGE" to "image/jpeg", stored.kind to stored.mediaType)
        assertEquals(48 to 64, stored.width to stored.height)
        assertNoTmp()
    }

    /** Passes [source] through, and runs [onEnd] when a read reports its end. */
    private class LockingAtEnd(source: InputStream, private val onEnd: () -> Unit) : FilterInputStream(source) {
        override fun read(): Int = super.read().also { if (it < 0) onEnd() }

        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it < 0) onEnd() }
    }

    // the media quality

    private fun bigPhoto(): ByteArray = TestImages.encode(TestImages.gradient(4_000, 3_000), Bitmap.CompressFormat.JPEG)

    private fun sizeOf(bytes: ByteArray): Pair<Int, Int> = BitmapFactory.decodeByteArray(bytes, 0, bytes.size).let { it.width to it.height }

    private suspend fun TestScope.assertPreparedAt(quality: MediaQuality, expected: Pair<Int, Int>) {
        // Given
        val source = bigPhoto()
        val row = pickedPhoto(source)

        // When
        val outcome = preparer(mediaQuality = FixedMediaQuality(quality)).prepare(row)

        // Then - its size in the row and in the blob, and still re-encoded and clean
        val stored = (outcome as PrepareOutcome.Prepared).item
        assertEquals(expected, stored.width to stored.height)
        val plaintext = decrypt(stored)
        assertEquals(expected, sizeOf(plaintext))
        assertEquals(GuardResult.Clean, ContainerMetadataGuard.checkImage(plaintext))
        assertFalse("the source's own bytes", plaintext.contentEquals(source))
    }

    @Test
    fun `should prepare a photo to 2 560 px when Settings holds standard`() = runTest {
        assertPreparedAt(MediaQuality.STANDARD, 2_560 to 1_920)
    }

    @Test
    fun `should prepare a photo to the HD edge of 3 840 px when Settings holds HD`() = runTest {
        assertPreparedAt(MediaQuality.HD, 3_840 to 2_880)
    }

    @Test
    fun `should strip a camera photo's metadata at HD as at standard`() = runTest {
        // Given - the camera photo, with EXIF, GPS, XMP and a comment
        val row = pickedPhoto(cameraPhoto)

        // When
        val outcome = preparer(mediaQuality = FixedMediaQuality(MediaQuality.HD)).prepare(row)

        // Then
        val plaintext = decrypt((outcome as PrepareOutcome.Prepared).item)
        assertEquals(GuardResult.Clean, ContainerMetadataGuard.checkImage(plaintext))
        val markers = TestImages.jpegMarkersBeforeScan(plaintext)
        assertTrue("markers $markers", markers.none { it in 0xE1..0xEF || it == 0xFE })
        assertEquals(48 to 64, sizeOf(plaintext))
    }

    @Test
    fun `should keep a whistle thread's photo at the whistle geometry whatever Settings holds, and not read it`() = runTest {
        // Given - HD in Settings, and a photo sent in a whistle thread
        database.conversationDao().insertConversation(testConversation(id = WHISTLE_ID, type = ConversationType.WHISTLE))
        database.messageDao().insertMessage(testMessage(WHISTLE_MESSAGE_ID, conversationId = WHISTLE_ID).copy(type = MessageType.IMAGE.name))
        val source = bigPhoto()
        sources.add(SOURCE, source, mediaType = "image/jpeg", name = "IMG_0042.jpg")
        val row = testItem(ITEM_ID, WHISTLE_MESSAGE_ID, TransferState.PREPARING, size = source.size.toLong(), sourceUri = SOURCE)
            .copy(kind = "IMAGE", mediaType = "image/jpeg", filename = null)
        database.attachmentDao().insertAttachments(listOf(row))
        val quality = FixedMediaQuality(MediaQuality.HD)

        // When
        val outcome = preparer(mediaQuality = quality).prepare(row)

        // Then - 2 048 x 1 536, exactly as at standard
        val stored = (outcome as PrepareOutcome.Prepared).item
        assertEquals(2_048 to 1_536, stored.width to stored.height)
        assertEquals(0, quality.reads)
    }

    @Test
    fun `should encode an HD photo that comes to more than a photo may at standard quality instead`() = runTest {
        // Given - a cap between what standard and what HD make of the photo
        val source = bigPhoto()
        val standard = reencoded(ImageReencoder(), source)
        val hd = (ImageReencoder().reencode(ByteArrayInputStream(source), source.size.toLong(), ImageGeometry.Chat, MediaQuality.HD) as ReencodeOutcome.Reencoded).use { it.encoded.inputStream().readBytes() }
        assertTrue("HD ${hd.size} over standard ${standard.size}", hd.size > standard.size)
        val capped = ImageReencoder(Build.VERSION.SDK_INT, ImageReencoder.PLATFORM_ENCODER, PhotoSizing.MAX_SOURCE_BYTES, (standard.size + hd.size) / 2)
        val row = pickedPhoto(source)

        // When
        val outcome = preparer(capped, FixedMediaQuality(MediaQuality.HD)).prepare(row)

        // Then - sent at standard, under the cap, not failed
        val stored = (outcome as PrepareOutcome.Prepared).item
        assertEquals(2_560 to 1_920, stored.width to stored.height)
        assertTrue(stored.size <= (standard.size + hd.size) / 2)
        assertArrayEquals(standard, decrypt(stored))
    }

    @Test
    fun `should still fail a photo that standard quality cannot bring under the cap either, after one more try`() = runTest {
        // Given - a cap below what standard makes of the photo
        val source = bigPhoto()
        val standard = reencoded(ImageReencoder(), source)
        val capped = ImageReencoder(Build.VERSION.SDK_INT, ImageReencoder.PLATFORM_ENCODER, PhotoSizing.MAX_SOURCE_BYTES, standard.size - 1)
        val row = pickedPhoto(source)

        // When
        val outcome = preparer(capped, FixedMediaQuality(MediaQuality.HD)).prepare(row)

        // Then
        assertRefusedAsPhoto(outcome)
    }

    @Test
    fun `should read the media quality only while the session is usable`() = runTest {
        // Given - the lock deadline has passed
        val row = pickedPhoto(cameraPhoto)
        usable = false
        val quality = FixedMediaQuality(MediaQuality.HD)

        // When
        val stopped = runCatching { preparer(mediaQuality = quality).prepare(row) }.exceptionOrNull()

        // Then - stopped before the encrypted preferences were touched
        assertTrue("stopped, not $stopped", stopped is CancellationException)
        assertEquals(0, quality.reads)
    }
}

package com.nyx.nyxchat.data.attachments.view

import coil3.ImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.decode.DataSource
import coil3.fetch.SourceFetchResult
import coil3.request.CachePolicy
import coil3.request.Options
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.data.attachments.crypto.BlobCipher
import com.nyx.nyxchat.data.attachments.crypto.NyxBlob
import com.nyx.nyxchat.data.attachments.crypto.TestJpeg
import com.nyx.nyxchat.data.attachments.decode.DecodeKind
import com.nyx.nyxchat.data.attachments.decode.ImageFormat
import com.nyx.nyxchat.data.attachments.decode.TestPng
import com.nyx.nyxchat.domain.attachment.model.AttachmentImageRef
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.TransferState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.RandomAccessFile

/**
 * [NyxAttachmentFetcher] (`docs/protocols/attachments.md`, "On the device"): an item's file decrypted chunk by chunk
 * through the real cipher into an Okio source that ends at the item's `size`, a preview's stored
 * thumbnail, the JPEG/PNG sniff before anything is handed on, and what it never reads: an object
 * that is not whole, a session that is not usable, a request that allows the disk cache.
 */
@OptIn(ExperimentalCoilApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class NyxAttachmentFetcherTest {

    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var fake: FakeViewStore

    @Before
    fun setUp() {
        fake = FakeViewStore(folder.newFolder("no_backup"))
    }

    // the item

    @Test
    fun `an available image decrypts to its plaintext across its chunks and stops at its size`() = runTest {
        // Given - three chunks of content and a fourth of padding only
        val content = jpegContent(150_000)
        fake.putItem(ITEM, content, paddedSize = 4L * NyxBlob.CHUNK_SIZE)

        // When
        val result = fetch(AttachmentImageRef.item(ITEM))

        // Then
        assertArrayEquals(content, result.source.source().readByteArray())
        assertEquals("image/jpeg", result.mimeType)
        assertEquals(DataSource.DISK, result.dataSource)
        val metadata = result.source.metadata as AttachmentImageMetadata
        assertEquals(DecodeKind.IMAGE, metadata.kind)
        assertEquals(ImageFormat.JPEG, metadata.format)
    }

    @Test
    fun `an organisation's image to a source, of its one size class, goes to the isolated decoder only`() = runTest {
        // Given - a whistle thread's image as the gateway sends it: padded to exactly 2 097 152 (docs/protocols/attachments.md)
        val content = jpegContent(1_500_000)
        fake.putItem(ITEM, content, paddedSize = 2_097_152)

        // When
        val result = fetch(AttachmentImageRef.item(ITEM))

        // Then - its bytes, marked for the isolated decoder, which alone decodes them
        assertArrayEquals(content, result.source.source().readByteArray())
        val metadata = result.source.metadata as AttachmentImageMetadata
        assertEquals(DecodeKind.IMAGE, metadata.kind)
        assertEquals(ImageFormat.JPEG, metadata.format)
    }

    @Test
    fun `a PNG is handed on as a PNG`() = runTest {
        val content = TestPng.header(32, 32)
        fake.putItem(ITEM, content, mediaType = "image/png")

        val result = fetch(AttachmentImageRef.item(ITEM))

        assertArrayEquals(content, result.source.source().readByteArray())
        assertEquals(ImageFormat.PNG, (result.source.metadata as AttachmentImageMetadata).format)
    }

    @Test
    fun `an image this device sent is read from its own copy`() = runTest {
        listOf(TransferState.ENCRYPTED, TransferState.UPLOADING, TransferState.UPLOADED, TransferState.FAILED).forEach { state ->
            val content = jpegContent(5_000, seed = state.ordinal)
            fake.putItem(ITEM, content, state = state)

            assertArrayEquals("$state", content, fetch(AttachmentImageRef.item(ITEM)).source.source().readByteArray())
        }
    }

    @Test
    fun `bytes that are not a JPEG or PNG are refused before anything decodes them`() = runTest {
        val heads = mapOf(
            "webp" to "RIFF\u0000\u0000\u0000\u0000WEBPVP8 ".toByteArray(Charsets.ISO_8859_1),
            "gif" to "GIF89a\u0001\u0000\u0001\u0000".toByteArray(Charsets.ISO_8859_1),
            "pdf" to "%PDF-1.7\n".toByteArray(Charsets.ISO_8859_1),
            "svg" to "<svg xmlns=\"http://www.w3.org/2000/svg\"/>".toByteArray(Charsets.ISO_8859_1),
        )
        heads.forEach { (name, head) ->
            fake.putItem(ITEM, head + randomContent(2_000))

            assertEquals(name, AttachmentViewException.Reason.TYPE_MISMATCH, failure(AttachmentImageRef.item(ITEM)))
        }
    }

    @Test
    fun `a JPEG claimed as a PNG is refused`() = runTest {
        fake.putItem(ITEM, jpegContent(2_000), mediaType = "image/png")

        assertEquals(AttachmentViewException.Reason.TYPE_MISMATCH, failure(AttachmentImageRef.item(ITEM)))
    }

    @Test
    fun `an item that is not an image is not read as one`() = runTest {
        listOf(AttachmentKind.VIDEO, AttachmentKind.VOICE, AttachmentKind.FILE).forEach { kind ->
            fake.putItem(ITEM, jpegContent(2_000), kind = kind)

            assertEquals("$kind", AttachmentViewException.Reason.TYPE_MISMATCH, failure(AttachmentImageRef.item(ITEM)))
        }
    }

    @Test
    fun `an image whose object is not whole on this device is not read`() = runTest {
        val notWhole = listOf(
            TransferState.REMOTE,
            TransferState.DOWNLOADING,
            TransferState.EXPIRED,
            TransferState.CORRUPT,
            TransferState.REFUSED,
            TransferState.PREPARING,
        )
        notWhole.forEach { state ->
            fake.putItem(ITEM, jpegContent(2_000), state = state)

            assertEquals("$state", AttachmentViewException.Reason.NOT_AVAILABLE, failure(AttachmentImageRef.item(ITEM)))
        }
    }

    @Test
    fun `an item with no row or no file is missing`() = runTest {
        assertEquals(AttachmentViewException.Reason.MISSING, failure(AttachmentImageRef.item(ITEM)))

        fake.putItem(ITEM, jpegContent(2_000))
        fake.files.fileFor(fake.fileName(ITEM)).delete()

        assertEquals(AttachmentViewException.Reason.MISSING, failure(AttachmentImageRef.item(ITEM)))
    }

    @Test
    fun `a chunk changed on disk fails the read when it is reached`() = runTest {
        // Given - the second chunk's ciphertext altered after the download was checked
        fake.putItem(ITEM, jpegContent(150_000))
        RandomAccessFile(fake.files.fileFor(fake.fileName(ITEM)), "rw").use { file ->
            val at = NyxBlob.chunkOffset(1) + 10
            file.seek(at)
            val byte = file.read()
            file.seek(at)
            file.write(byte xor 0x01)
        }
        val source = fetch(AttachmentImageRef.item(ITEM)).source.source()

        // When
        val failure = runCatching { source.readByteArray() }.exceptionOrNull()

        // Then
        assertEquals(AttachmentViewException.Reason.CORRUPT, (failure as AttachmentViewException).reason)
    }

    // the preview

    @Test
    fun `a preview hands on the stored thumbnail`() = runTest {
        val thumb = TestJpeg.header(32, 24)
        fake.thumbnails[ITEM] = thumb

        val result = fetch(AttachmentImageRef.preview(ITEM))

        assertArrayEquals(thumb, result.source.source().readByteArray())
        val metadata = result.source.metadata as AttachmentImageMetadata
        assertEquals(DecodeKind.THUMBNAIL, metadata.kind)
        assertEquals(ImageFormat.JPEG, metadata.format)
    }

    @Test
    fun `a preview that is neither JPEG nor PNG is refused, and a missing one is missing`() = runTest {
        assertEquals(AttachmentViewException.Reason.MISSING, failure(AttachmentImageRef.preview(ITEM)))

        fake.thumbnails[ITEM] = "GIF89a\u0001\u0000\u0001\u0000".toByteArray(Charsets.ISO_8859_1)

        assertEquals(AttachmentViewException.Reason.TYPE_MISMATCH, failure(AttachmentImageRef.preview(ITEM)))
    }

    // what is never read

    @Test
    fun `nothing is read once the session is not usable`() = runTest {
        fake.putItem(ITEM, jpegContent(2_000))
        fake.thumbnails[ITEM] = TestJpeg.header(32, 24)
        fake.usable = false

        assertEquals(AttachmentViewException.Reason.SESSION_CLOSED, failure(AttachmentImageRef.item(ITEM)))
        assertEquals(AttachmentViewException.Reason.SESSION_CLOSED, failure(AttachmentImageRef.preview(ITEM)))
        assertEquals(0, fake.reads.get())
    }

    @Test
    fun `an item's source decrypts no further chunk once the session is not usable`() = runTest {
        // Given - an image of three chunks, the first decrypted for the sniff
        fake.putItem(ITEM, jpegContent(150_000))
        val source = fetch(AttachmentImageRef.item(ITEM)).source.source()

        // When - the session closes before the decoder reads on, as for a request queued past the lock
        fake.usable = false
        val failure = runCatching { source.readByteArray() }.exceptionOrNull()

        // Then
        assertEquals(AttachmentViewException.Reason.SESSION_CLOSED, (failure as AttachmentViewException).reason)
    }

    @Test
    fun `a request that allows Coil's disk cache gets no fetcher`() {
        listOf(CachePolicy.ENABLED, CachePolicy.READ_ONLY, CachePolicy.WRITE_ONLY).forEach { policy ->
            assertNull("$policy", fetcher().create(AttachmentImageRef.item(ITEM), options(policy), mock<ImageLoader>()))
        }
        assertTrue(fetcher().create(AttachmentImageRef.item(ITEM), options(CachePolicy.DISABLED), mock<ImageLoader>()) != null)
    }

    private fun fetcher() = NyxAttachmentFetcher(fake.store, BlobCipher(), Dispatchers.Unconfined)

    private fun options(diskCachePolicy: CachePolicy = CachePolicy.DISABLED) = Options(RuntimeEnvironment.getApplication(), diskCachePolicy = diskCachePolicy)

    private suspend fun fetch(ref: AttachmentImageRef): SourceFetchResult = fetcher().create(ref, options(), mock<ImageLoader>())!!.fetch() as SourceFetchResult

    private suspend fun failure(ref: AttachmentImageRef): AttachmentViewException.Reason? = (runCatching { fetch(ref) }.exceptionOrNull() as? AttachmentViewException)?.reason

    private companion object {
        const val ITEM = "item-1"
    }
}

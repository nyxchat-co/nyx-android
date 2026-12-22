package com.nyx.nyxchat.data.attachments.view

import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.data.attachments.crypto.BlobBuckets
import com.nyx.nyxchat.data.attachments.crypto.BlobCipher
import com.nyx.nyxchat.data.attachments.crypto.NyxBlob
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.TransferState
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.InterruptedIOException
import java.io.RandomAccessFile

/**
 * [BlobDataSource] (`docs/protocols/attachments.md`, "On the device"): a plaintext position mapped to its chunk, each
 * chunk decrypted and verified by the real cipher, `size` bytes at most; only a video or a voice
 * note whose first bytes are the MP4 it claims; and for a video still downloading, a read past
 * what landed that waits for the `.part` to grow, ends when the item leaves `DOWNLOADING`, and
 * gives up when nothing lands for the stall timeout, while a voice note waits until it is whole.
 *
 * Time is a counter: each wait advances it by its poll interval and runs [onSleep], which plays
 * the download.
 */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class BlobDataSourceTest {

    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var fake: FakeViewStore

    private var now = 0L
    private val sleeps = mutableListOf<Long>()
    private var onSleep: () -> Unit = {}

    @Before
    fun setUp() {
        fake = FakeViewStore(folder.newFolder("no_backup"))
    }

    // a whole item

    @Test
    fun `a whole item reads across its chunk boundaries to its size and no further`() {
        // Given - three chunks of content and a fourth of padding only
        val content = mp4Content(200_000)
        putVideo(content, paddedSize = 4L * NyxBlob.CHUNK_SIZE)
        val source = source()

        // When
        val length = source.open(spec())
        val read = source.readAll(bufferSize = 10_007)

        // Then
        assertEquals(200_000L, length)
        assertArrayEquals(content, read)
        assertEquals(C.RESULT_END_OF_INPUT, source.read(ByteArray(16), 0, 16))
        assertEquals(emptyList<Long>(), sleeps)
        source.close()
    }

    @Test
    fun `a read starts at the requested position, and a bounded one stops at its length`() {
        val content = mp4Content(200_000)
        putVideo(content)

        val straddling = source()
        assertEquals(200_000L - 65_530, straddling.open(spec(position = 65_530)))
        assertArrayEquals(content.copyOfRange(65_530, 200_000), straddling.readAll())
        straddling.close()

        val bounded = source()
        assertEquals(70_000L, bounded.open(spec(position = 100_000, length = 70_000)))
        assertArrayEquals(content.copyOfRange(100_000, 170_000), bounded.readAll())
        bounded.close()
    }

    @Test
    fun `a position at the size reads nothing, and one past it is out of range`() {
        putVideo(mp4Content(1_000))

        val atEnd = source()
        assertEquals(0L, atEnd.open(spec(position = 1_000)))
        assertEquals(C.RESULT_END_OF_INPUT, atEnd.read(ByteArray(16), 0, 16))
        atEnd.close()

        val past = source()
        val failure = runCatching { past.open(spec(position = 1_001)) }.exceptionOrNull()
        assertEquals(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE, (failure as DataSourceException).reason)
        past.close()
    }

    @Test
    fun `a chunk changed on disk fails the read when it is reached, after the chunks before it`() {
        // Given
        val content = mp4Content(200_000)
        putVideo(content)
        RandomAccessFile(fake.files.fileFor(fake.fileName(ITEM)), "rw").use { file ->
            val at = NyxBlob.chunkOffset(1) + 10
            file.seek(at)
            val byte = file.read()
            file.seek(at)
            file.write(byte xor 0x01)
        }
        val source = source()
        source.open(spec())

        // When
        val first = source.readExactly(NyxBlob.CHUNK_SIZE)
        val failure = runCatching { source.read(ByteArray(16), 0, 16) }.exceptionOrNull()

        // Then
        assertArrayEquals(content.copyOf(NyxBlob.CHUNK_SIZE), first)
        assertEquals(AttachmentViewException.Reason.CORRUPT, reasonOf(failure))
        source.close()
    }

    @Test
    fun `an item that is not here to read is not opened`() {
        assertEquals(AttachmentViewException.Reason.MISSING, openFailure())

        listOf(TransferState.REMOTE, TransferState.EXPIRED, TransferState.CORRUPT, TransferState.REFUSED, TransferState.PREPARING).forEach { state ->
            putVideo(mp4Content(1_000), state = state)

            assertEquals("$state", AttachmentViewException.Reason.NOT_AVAILABLE, openFailure())
        }
        assertEquals(emptyList<Long>(), sleeps)
    }

    @Test
    fun `a data spec for another item is refused`() {
        putVideo(mp4Content(1_000))
        putVideo(mp4Content(1_000), id = "item-2")

        assertEquals(AttachmentViewException.Reason.MISSING, openFailure(spec(id = "item-2")))
    }

    @Test
    fun `nothing opens once the session is not usable`() {
        putVideo(mp4Content(1_000))
        fake.usable = false

        assertEquals(AttachmentViewException.Reason.SESSION_CLOSED, openFailure())
        assertEquals(0, fake.reads.get())
    }

    @Test
    fun `an image or a file is never opened, whatever its bytes`() {
        listOf(AttachmentKind.IMAGE to "image/jpeg", AttachmentKind.FILE to "video/mp4").forEach { (kind, mediaType) ->
            // Bytes a video would play from
            fake.putItem(ITEM, mp4Content(1_000), kind = kind, mediaType = mediaType)

            assertEquals("$kind", AttachmentViewException.Reason.TYPE_MISMATCH, openFailure())
        }
    }

    @Test
    fun `bytes that are not the MP4 the item claims are refused before any byte is served`() {
        val cases = mapOf(
            "random bytes as a video" to Triple(AttachmentKind.VIDEO, "video/mp4", randomContent(100_000)),
            "a JPEG as a video" to Triple(AttachmentKind.VIDEO, "video/mp4", jpegContent(100_000)),
            "QuickTime as a video" to Triple(AttachmentKind.VIDEO, "video/mp4", mp4Content(100_000, brand = "qt  ")),
            "M4A as a video" to Triple(AttachmentKind.VIDEO, "video/mp4", mp4Content(100_000, brand = "M4A ")),
            "an MP4 claimed as QuickTime" to Triple(AttachmentKind.VIDEO, "video/quicktime", mp4Content(100_000)),
            "a voice note claimed as a video" to Triple(AttachmentKind.VOICE, "video/mp4", mp4Content(100_000)),
            "random bytes as a voice note" to Triple(AttachmentKind.VOICE, "audio/mp4", randomContent(100_000)),
        )
        cases.forEach { (name, case) ->
            val (kind, mediaType, content) = case
            fake.putItem(ITEM, content, kind = kind, mediaType = mediaType)

            assertEquals(name, AttachmentViewException.Reason.TYPE_MISMATCH, openFailure())
            // A seek into a later chunk is sniffed from the first one too
            assertEquals(name, AttachmentViewException.Reason.TYPE_MISMATCH, openFailure(spec(position = 70_000)))
        }
    }

    // a download in progress

    @Test
    fun `a read past what a download holds waits for the part to grow, and goes on once it is whole`() {
        // Given - the header and the first chunk landed; each wait lands one more chunk, and the
        // last one completes the download the way the downloader does: rename, then AVAILABLE
        val content = mp4Content(200_000)
        val sealed = fake.putDownloading(ITEM, content, landed = NyxBlob.chunkOffset(1).toInt())
        val part = fake.files.partialFileFor(fake.fileName(ITEM))
        onSleep = {
            val landed = part.length().toInt()
            val next = minOf(sealed.bytes.size, landed + NyxBlob.CIPHERTEXT_CHUNK_SIZE)
            part.appendBytes(sealed.bytes.copyOfRange(landed, next))
            if (next == sealed.bytes.size) {
                part.renameTo(fake.files.fileFor(fake.fileName(ITEM)))
                fake.setState(ITEM, TransferState.AVAILABLE)
            }
        }
        val source = source()

        // When - a seek into the third chunk
        source.open(spec(position = 140_000))
        val read = source.readAll()

        // Then
        assertArrayEquals(content.copyOfRange(140_000, 200_000), read)
        assertTrue("waited $sleeps", sleeps.size >= 2)
        assertTrue(sleeps.all { it == BlobDataSource.POLL_INTERVAL_MS })
        source.close()
    }

    @Test
    fun `a download that has not written its part yet is waited for`() {
        val content = mp4Content(50_000)
        val sealed = fake.putDownloading(ITEM, content, landed = null)
        val part = fake.files.partialFileFor(fake.fileName(ITEM))
        onSleep = {
            if (sleeps.size == 2) {
                part.parentFile?.mkdirs()
                part.writeBytes(sealed.bytes)
            }
        }
        val source = source()

        source.open(spec())

        assertArrayEquals(content, source.readAll())
        assertEquals(2, sleeps.size)
        source.close()
    }

    @Test
    fun `a download that ends expired, corrupt or stopped while a read waits fails the read`() {
        listOf(TransferState.EXPIRED, TransferState.CORRUPT, TransferState.REMOTE).forEach { state ->
            // Given - only the first chunk landed, and the download ends on the second wait
            sleeps.clear()
            fake.putDownloading(ITEM, mp4Content(200_000), landed = NyxBlob.chunkOffset(1).toInt())
            onSleep = { if (sleeps.size == 2) fake.setState(ITEM, state) }
            val source = source()
            source.open(spec())
            source.readExactly(NyxBlob.CHUNK_SIZE)

            // When
            val failure = runCatching { source.read(ByteArray(16), 0, 16) }.exceptionOrNull()

            // Then
            assertEquals("$state", AttachmentViewException.Reason.NOT_AVAILABLE, reasonOf(failure))
            assertEquals("$state", 2, sleeps.size)
            source.close()
        }
    }

    @Test
    fun `the app lock ends a read that waits for a download`() {
        // Given - only the first chunk landed, and the lock deadline passes on the second wait
        fake.putDownloading(ITEM, mp4Content(200_000), landed = NyxBlob.chunkOffset(1).toInt())
        onSleep = { if (sleeps.size == 2) fake.usable = false }
        val source = source()
        source.open(spec())
        source.readExactly(NyxBlob.CHUNK_SIZE)

        // When
        val failure = runCatching { source.read(ByteArray(16), 0, 16) }.exceptionOrNull()

        // Then - the next check of the row finds the session closed, and the read ends
        assertEquals(AttachmentViewException.Reason.SESSION_CLOSED, reasonOf(failure))
        assertEquals(2, sleeps.size)
        source.close()
    }

    @Test
    fun `a chunk that has partly landed is not served until the whole of it is there and verified`() {
        // Given - the first chunk and half of the second landed; the second wait lands the rest
        val content = mp4Content(200_000)
        val sealed = fake.putDownloading(ITEM, content, landed = (NyxBlob.chunkOffset(1) + NyxBlob.CIPHERTEXT_CHUNK_SIZE / 2).toInt())
        val part = fake.files.partialFileFor(fake.fileName(ITEM))
        onSleep = { if (sleeps.size == 2) part.appendBytes(sealed.bytes.copyOfRange(part.length().toInt(), NyxBlob.chunkOffset(2).toInt())) }
        val source = source()
        source.open(spec())
        source.readExactly(NyxBlob.CHUNK_SIZE)

        // When - a read into the second chunk
        val buffer = ByteArray(NyxBlob.CHUNK_SIZE)
        val count = source.read(buffer, 0, buffer.size)

        // Then - it waited for the whole chunk, and served its plaintext only
        assertEquals(2, sleeps.size)
        assertEquals(NyxBlob.CHUNK_SIZE, count)
        assertArrayEquals(content.copyOfRange(NyxBlob.CHUNK_SIZE, 2 * NyxBlob.CHUNK_SIZE), buffer)
        source.close()
    }

    @Test
    fun `a chunk that lands damaged fails the read, serving nothing of it`() {
        // Given - the second chunk lands with one bit flipped
        val sealed = fake.putDownloading(ITEM, mp4Content(200_000), landed = NyxBlob.chunkOffset(1).toInt())
        val part = fake.files.partialFileFor(fake.fileName(ITEM))
        onSleep = {
            val chunk = sealed.bytes.copyOfRange(NyxBlob.chunkOffset(1).toInt(), NyxBlob.chunkOffset(2).toInt())
            chunk[100] = (chunk[100].toInt() xor 0x01).toByte()
            part.appendBytes(chunk)
        }
        val source = source()
        source.open(spec())
        source.readExactly(NyxBlob.CHUNK_SIZE)
        val buffer = ByteArray(16)

        // When
        val failure = runCatching { source.read(buffer, 0, buffer.size) }.exceptionOrNull()

        // Then
        assertEquals(AttachmentViewException.Reason.CORRUPT, reasonOf(failure))
        assertArrayEquals(ByteArray(16), buffer)
        source.close()
    }

    @Test
    fun `a wait in which nothing lands gives up after the stall timeout, and each landing restarts it`() {
        // Given - one more chunk lands on the first wait, then nothing
        val sealed = fake.putDownloading(ITEM, mp4Content(300_000), landed = NyxBlob.chunkOffset(1).toInt())
        val part = fake.files.partialFileFor(fake.fileName(ITEM))
        onSleep = {
            if (sleeps.size == 1) part.appendBytes(sealed.bytes.copyOfRange(part.length().toInt(), NyxBlob.chunkOffset(2).toInt()))
        }
        val source = source()
        source.open(spec(position = 3L * NyxBlob.CHUNK_SIZE))

        // When
        val failure = runCatching { source.read(ByteArray(16), 0, 16) }.exceptionOrNull()

        // Then
        assertEquals(AttachmentViewException.Reason.STALLED, reasonOf(failure))
        assertEquals(BlobDataSource.POLL_INTERVAL_MS + BlobDataSource.STALL_TIMEOUT_MS, now)
        source.close()
    }

    @Test
    fun `a wait that is interrupted ends the read`() {
        fake.putDownloading(ITEM, mp4Content(200_000), landed = NyxBlob.chunkOffset(1).toInt())
        val source = BlobDataSource.Factory(ITEM, fake.store, BlobCipher(), clock = { now }, sleep = { throw InterruptedException() }).createDataSource()
        source.open(spec(position = 2L * NyxBlob.CHUNK_SIZE))

        val failure = runCatching { source.read(ByteArray(16), 0, 16) }.exceptionOrNull()

        assertTrue("$failure", failure is InterruptedIOException)
        assertTrue(Thread.interrupted())
        source.close()
    }

    @Test
    fun `a voice note is not opened while it downloads, and plays once it is whole`() {
        // Given - the header and the first chunk of a voice note landed, which a video would play from
        val content = mp4Content(200_000, brand = "M4A ")
        fake.putDownloading(ITEM, content, landed = NyxBlob.chunkOffset(1).toInt(), kind = AttachmentKind.VOICE)

        // Then - refused at once, with no wait
        assertEquals(AttachmentViewException.Reason.NOT_AVAILABLE, openFailure())
        assertEquals(emptyList<Long>(), sleeps)

        // When - it is whole
        fake.putItem(ITEM, content, kind = AttachmentKind.VOICE, mediaType = "audio/mp4")
        val source = source()
        source.open(spec())

        // Then
        assertArrayEquals(content, source.readAll())
        source.close()
    }

    @Test
    fun `a download whose first chunk is not an MP4 is refused once that chunk lands`() {
        val sealed = fake.putDownloading(ITEM, randomContent(200_000), landed = NyxBlob.chunkOffset(0).toInt())
        val part = fake.files.partialFileFor(fake.fileName(ITEM))
        onSleep = { part.writeBytes(sealed.bytes.copyOf(NyxBlob.chunkOffset(1).toInt())) }

        assertEquals(AttachmentViewException.Reason.TYPE_MISMATCH, openFailure())
        assertEquals(1, sleeps.size)
    }

    /** Seals [content] as a video and stores its row in [state]. */
    private fun putVideo(content: ByteArray, state: TransferState = TransferState.AVAILABLE, id: String = ITEM, paddedSize: Long = BlobBuckets.pad(content.size.toLong())) = fake.putItem(id, content, state, AttachmentKind.VIDEO, "video/mp4", paddedSize)

    private fun source(): BlobDataSource = BlobDataSource.Factory(
        ITEM,
        fake.store,
        BlobCipher(),
        clock = { now },
        sleep = { millis ->
            sleeps += millis
            now += millis
            onSleep()
        },
    ).createDataSource()

    private fun spec(position: Long = 0, length: Long = C.LENGTH_UNSET.toLong(), id: String = ITEM): DataSpec = DataSpec.Builder().setUri(BlobDataSource.uriFor(id)).setPosition(position).setLength(length).build()

    private fun openFailure(spec: DataSpec = spec()): AttachmentViewException.Reason? {
        val source = source()
        val failure = runCatching { source.open(spec) }.exceptionOrNull()
        source.close()
        return reasonOf(failure)
    }

    private fun reasonOf(failure: Throwable?): AttachmentViewException.Reason? = generateSequence(failure) { it.cause }.filterIsInstance<AttachmentViewException>().firstOrNull()?.reason

    private fun BlobDataSource.readAll(bufferSize: Int = 7_001): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(bufferSize)
        while (true) {
            val count = read(buffer, 0, buffer.size)
            if (count == C.RESULT_END_OF_INPUT) return out.toByteArray()
            out.write(buffer, 0, count)
        }
    }

    private fun BlobDataSource.readExactly(length: Int): ByteArray {
        val out = ByteArray(length)
        var filled = 0
        while (filled < length) {
            val count = read(out, filled, length - filled)
            check(count > 0) { "ended at $filled" }
            filled += count
        }
        return out
    }

    private companion object {
        const val ITEM = "item-1"
    }
}

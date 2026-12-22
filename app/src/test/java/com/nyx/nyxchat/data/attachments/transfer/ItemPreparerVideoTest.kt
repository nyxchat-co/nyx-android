package com.nyx.nyxchat.data.attachments.transfer

import android.graphics.Color
import androidx.room.Room
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.data.attachments.AttachmentFileStore
import com.nyx.nyxchat.data.attachments.crypto.BlobBuckets
import com.nyx.nyxchat.data.attachments.crypto.BlobCipher
import com.nyx.nyxchat.data.attachments.crypto.MediaSniffer
import com.nyx.nyxchat.data.attachments.media.FakeVideoTranscoder
import com.nyx.nyxchat.data.attachments.media.ImageReencoder
import com.nyx.nyxchat.data.attachments.media.TestImages
import com.nyx.nyxchat.data.attachments.media.TestMp4
import com.nyx.nyxchat.data.attachments.media.Thumbnailer
import com.nyx.nyxchat.data.attachments.media.TranscodeOutcome
import com.nyx.nyxchat.data.attachments.media.VideoProbe
import com.nyx.nyxchat.data.attachments.media.VideoProbeOutcome
import com.nyx.nyxchat.data.attachments.media.VideoRefusal
import com.nyx.nyxchat.data.attachments.media.VideoTranscoder
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.AttachmentEntity
import com.nyx.nyxchat.domain.attachment.model.MediaQuality
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.MessageType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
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
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest

/**
 * Step 2 of the send pipeline for a picked video (`docs/protocols/attachments.md`, "On the device"): probed
 * first, and refused over 15 minutes before anything is transcoded; transcoded into a file under
 * `tmp/`; that output checked by the guard and given the thumbnail of its first frame; then only
 * the output is encrypted into the item's file, and the item stored `ENCRYPTED` with the output's
 * size and length and its preview in one compare-and-set. The plaintext in `tmp/` is gone however
 * it ends, and a failure fails the item and nothing else.
 *
 * The transcoder is a fake ([FakeVideoTranscoder]) that writes a container built box by box; the
 * real one's own rules are [com.nyx.nyxchat.data.attachments.media.TransformerVideoTranscoderTest]'s.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ItemPreparerVideoTest {

    private companion object {
        const val MESSAGE_ID = "message-1"
        const val ITEM_ID = "item-1"
        const val SOURCE = "content://media/picker/0/com.android.providers.media.photopicker/media/1000054321"

        /** What the probe reads of the picked video: a phone held upright, 4K, a minute long. */
        val PROBED = VideoProbe(3_840, 2_160, 90, 61_500)
    }

    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var database: TestAppDatabase
    private lateinit var store: TransferStore
    private val sources = FakeAttachmentSources()
    private val cipher = BlobCipher()
    private lateinit var noBackupDir: File
    private var usable = true

    /** What the transcoder writes and reads back: dimensions and length of its own, unlike the probe's. */
    private val transcoder = FakeVideoTranscoder(
        probeAnswer = VideoProbeOutcome.Probed(PROBED),
        output = TestMp4.streamableVideo(mdat = ByteArray(150_000) { (it % 251).toByte() }),
        transcoded = TranscodeOutcome.Transcoded(718, 1_280, 61_480),
        frame = { TestImages.cornered(320, 568, Color.BLUE, Color.RED) },
    )

    @Before
    fun setUp() = runTest {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        store = TransferStore(database.attachmentDao(), database.messageDao(), database.transactionRunner())
        noBackupDir = folder.newFolder("no_backup")
        database.conversationDao().insertConversation(testConversation())
        database.messageDao().insertMessage(testMessage(MESSAGE_ID).copy(type = MessageType.VIDEO.name))
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun TestScope.preparer(mediaQuality: FixedMediaQuality = FixedMediaQuality()): ItemPreparer {
        val files = AttachmentFileStore({ emptyList() }, StandardTestDispatcher(testScheduler), { noBackupDir })
        return ItemPreparer(store, sources, files, cipher, ImageReencoder(), Thumbnailer(), transcoder, { usable }, mediaQuality, StandardTestDispatcher(testScheduler))
    }

    /** A `PREPARING` video row as the composer stores a picked video: the provider's type and size, no name. */
    private suspend fun pickedVideo(mediaType: String = "video/quicktime"): AttachmentEntity {
        // The bytes are never read: the transcoder reads the source itself
        sources.add(SOURCE, ByteArray(4_096) { 1 }, mediaType = mediaType, name = "PXL_20261005_143012.mp4")
        val row = testItem(ITEM_ID, MESSAGE_ID, TransferState.PREPARING, size = 4_096, sourceUri = SOURCE)
            .copy(kind = "VIDEO", mediaType = mediaType, filename = null)
        database.attachmentDao().insertAttachments(listOf(row))
        return row
    }

    /** Every file under `noBackupFilesDir`, by its path there. */
    private fun filesOnDisk() = noBackupDir.walkTopDown().filter { it.isFile }.map { it.relativeTo(noBackupDir).path }.toList()

    private fun tmpFiles() = File(noBackupDir, "tmp").listFiles().orEmpty().map { it.name }

    private fun decrypt(item: AttachmentEntity): ByteArray {
        val output = ByteArrayOutputStream()
        File(File(noBackupDir, "attachments"), item.localFile!!).inputStream().use { cipher.decrypt(it, output, item.blobKey!!, item.size, item.paddedSize, item.digest!!) }
        return output.toByteArray()
    }

    /** A picked video the preparer did not send: still the row the composer stored, nothing encrypted, kept or released, `tmp/` empty. */
    private suspend fun assertNothingSent(keepsFileName: Boolean = false) {
        val stored = database.attachmentDao().getAttachment(ITEM_ID)!!
        assertEquals("VIDEO", stored.kind)
        assertEquals(TransferState.PREPARING.name, stored.transferState)
        if (!keepsFileName) assertNull(stored.localFile)
        assertNull(stored.blobKey)
        assertNull(stored.durationMs)
        assertEquals(SOURCE, stored.sourceUri)
        assertEquals(emptyList<String>(), sources.released)
        assertNull(database.attachmentDao().getPreview(ITEM_ID))
        assertEquals(emptyList<String>(), filesOnDisk())
        assertEquals(emptyList<String>(), tmpFiles())
    }

    // a picked video

    @Test
    fun `should transcode a picked video into tmp, encrypt only the output and store its size, length and thumbnail`() = runTest {
        // Given
        val row = pickedVideo()

        // When
        val outcome = preparer().prepare(row)

        // Then - probed, then transcoded from the source into a file under tmp/, as probed
        assertEquals(listOf(SOURCE), transcoder.probes)
        val (source, output, probe) = transcoder.transcodes.single()
        assertEquals(SOURCE, source)
        assertEquals(File(noBackupDir, "tmp"), output.parentFile)
        assertEquals(PROBED, probe)

        // ...the row: ENCRYPTED, an MP4 of the output's size and length, its source cleared and its grant given back
        val stored = database.attachmentDao().getAttachment(ITEM_ID)!!
        assertEquals(stored, (outcome as PrepareOutcome.Prepared).item)
        assertEquals(TransferState.ENCRYPTED.name, stored.transferState)
        assertEquals("VIDEO", stored.kind)
        assertEquals("video/mp4" to "video/mp4", stored.mediaType to stored.sniffedType)
        assertEquals(718 to 1_280, stored.width to stored.height)
        assertEquals(61_480L, stored.durationMs)
        assertNull(stored.filename)
        assertNull(stored.sourceUri)
        assertEquals(listOf(SOURCE), sources.released)

        // ...the blob: exactly the transcoder's output
        val plaintext = decrypt(stored)
        assertArrayEquals(transcoder.output, plaintext)
        assertEquals(plaintext.size.toLong(), stored.size)
        assertEquals(BlobBuckets.pad(stored.size), stored.paddedSize)
        assertArrayEquals(MessageDigest.getInstance("SHA-256").digest(File(File(noBackupDir, "attachments"), stored.localFile!!).readBytes()), stored.digest)

        // ...the thumbnail of the output's first frame, in its own table, and the frame recycled
        assertEquals(listOf(output), transcoder.frames)
        val thumb = database.attachmentDao().getPreview(ITEM_ID)!!.thumb!!
        assertTrue(thumb.size <= 2_048)
        val frame = MediaSniffer.jpegFrame(thumb)!!
        assertTrue("${frame.width} x ${frame.height}", frame.baseline && frame.width == 72 && frame.height == 128)
        assertTrue(transcoder.handedOut.single().isRecycled)

        // ...and no plaintext left: attachments/ holds only the ciphertext, tmp/ nothing
        assertEquals(listOf("attachments/${stored.localFile}"), filesOnDisk())
        assertEquals(emptyList<String>(), tmpFiles())
    }

    @Test
    fun `should send a video without a thumbnail when no frame of it decodes`() = runTest {
        // Given
        transcoder.frame = { null }
        val row = pickedVideo()

        // When
        val outcome = preparer().prepare(row)

        // Then
        assertEquals(TransferState.ENCRYPTED.name, (outcome as PrepareOutcome.Prepared).item.transferState)
        assertNull(database.attachmentDao().getPreview(ITEM_ID))
        assertEquals(emptyList<String>(), tmpFiles())
    }

    // refusals

    @Test
    fun `should refuse a video over 15 minutes before transcoding anything`() = runTest {
        // Given
        transcoder.probeAnswer = VideoProbeOutcome.Refused(VideoRefusal.TOO_LONG)
        val row = pickedVideo()

        // When
        val outcome = preparer().prepare(row)

        // Then - a reason of its own, no transcode, not even a tmp/ file
        assertEquals(PrepareOutcome.Failed(SendFailure.TOO_LONG), outcome)
        assertEquals(emptyList<Triple<String, File, VideoProbe>>(), transcoder.transcodes)
        assertFalse("tmp/ was created", File(noBackupDir, "tmp").exists())
        assertNothingSent()
    }

    @Test
    fun `should fail for good when the probe reads no video`() = runTest {
        transcoder.probeAnswer = VideoProbeOutcome.Refused(VideoRefusal.FAILED)
        val row = pickedVideo()

        val outcome = preparer().prepare(row)

        assertEquals(PrepareOutcome.Failed(SendFailure.PREPARE_FAILED), outcome)
        assertEquals(emptyList<Triple<String, File, VideoProbe>>(), transcoder.transcodes)
        assertNothingSent()
    }

    @Test
    fun `should fail as source gone, probing nothing, when the grant is gone`() = runTest {
        val row = pickedVideo()
        sources.granted -= SOURCE

        val outcome = preparer().prepare(row)

        assertEquals(PrepareOutcome.Failed(SendFailure.SOURCE_GONE), outcome)
        assertEquals(emptyList<String>(), transcoder.probes)
        assertNothingSent()
    }

    @Test
    fun `should fail for good, deleting what the transcode wrote, when the transcode fails`() = runTest {
        // Given - a transcode that writes half a file and then fails, and one that loses its source
        val outcomes = mapOf(VideoRefusal.FAILED to SendFailure.PREPARE_FAILED, VideoRefusal.SOURCE_GONE to SendFailure.SOURCE_GONE)
        for ((refusal, failure) in outcomes) {
            transcoder.onTranscode = { output, _ ->
                output.writeBytes(TestMp4.streamableVideo().copyOf(200))
                TranscodeOutcome.Failed(refusal)
            }
            database.attachmentDao().deleteForMessage(MESSAGE_ID)
            val row = pickedVideo()

            // When
            val outcome = preparer().prepare(row)

            // Then
            assertEquals("$refusal", PrepareOutcome.Failed(failure), outcome)
            assertNothingSent()
        }
    }

    @Test
    fun `should fail for good, sending nothing of it, when the transcoded video carries a container time`() = runTest {
        // Given - a muxer that regressed into stamping the clock
        transcoder.output = TestMp4.streamableVideo(mvhd = TestMp4.mvhd(creation = 3_900_000_000))
        val row = pickedVideo()

        // When
        val outcome = preparer().prepare(row)

        // Then - refused before the thumbnail or the encryption
        assertEquals(PrepareOutcome.Failed(SendFailure.PREPARE_FAILED), outcome)
        assertEquals(emptyList<File>(), transcoder.frames)
        assertNothingSent()
    }

    @Test
    fun `should fail for good when the transcoded video is not the MP4 a receiver plays`() = runTest {
        // Given - a container the guard passes but whose brand sniffs as QuickTime
        val mp4 = TestMp4.streamableVideo()
        transcoder.output = mp4.copyOf().also { "qt  ".toByteArray().copyInto(it, 8) }
        val row = pickedVideo()

        // When
        val outcome = preparer().prepare(row)

        // Then
        assertEquals(PrepareOutcome.Failed(SendFailure.PREPARE_FAILED), outcome)
        assertNothingSent()
    }

    @Test
    fun `should fail the item and nothing else when the transcoder throws what nobody expected`() = runTest {
        transcoder.onTranscode = { output, _ ->
            output.writeBytes(ByteArray(100))
            throw IllegalStateException("codec released twice")
        }
        val row = pickedVideo()

        val outcome = preparer().prepare(row)

        assertEquals(PrepareOutcome.Failed(SendFailure.PREPARE_FAILED), outcome)
        assertNothingSent()
    }

    @Test
    fun `should write no preview for an item a permanent failure moved while it was transcoded`() = runTest {
        // Given - another item of the message fails for good during the transcode
        transcoder.onTranscode = { output, _ ->
            store.failMessage(MESSAGE_ID)
            output.writeBytes(transcoder.output)
            transcoder.transcoded
        }
        val row = pickedVideo()

        // When
        val outcome = preparer().prepare(row)

        // Then
        assertEquals(PrepareOutcome.Failed(SendFailure.PREPARE_FAILED), outcome)
        assertEquals(TransferState.FAILED.name, database.attachmentDao().getAttachment(ITEM_ID)!!.transferState)
        assertNull(database.attachmentDao().getPreview(ITEM_ID))
        assertEquals(emptyList<String>(), filesOnDisk())
        assertEquals(emptyList<String>(), tmpFiles())
    }

    // stopping

    @Test
    fun `should stop the transcode when the pass is cancelled, deleting its output`() = runTest {
        // Given - a transcode that has written part of its output and runs until it is stopped
        val started = CompletableDeferred<Unit>()
        transcoder.onTranscode = { output, _ ->
            output.writeBytes(ByteArray(50_000))
            started.complete(Unit)
            awaitCancellation()
        }
        val row = pickedVideo()
        val preparing = async { preparer().prepare(row) }
        started.await()
        assertEquals(1, tmpFiles().size)

        // When - the app lock, or a cancel of the message, stops the pass
        preparing.cancel()
        val stopped = runCatching { preparing.await() }.exceptionOrNull()

        // Then - the transcode was stopped, and nothing of the video is left
        assertTrue("stopped, not $stopped", stopped is CancellationException)
        assertTrue(transcoder.stoppedBy.single() is CancellationException)
        assertNothingSent(keepsFileName = true)
    }

    @Test
    fun `should stop the transcode once the session is no longer usable`() = runTest {
        // Given - a transcode that checks in as it works, and a logout on the third check
        var checks = 0
        transcoder.onTranscode = { output, checkpoint ->
            output.writeBytes(ByteArray(10_000))
            while (checks < 10) {
                if (++checks == 3) usable = false
                checkpoint()
                yield()
            }
            transcoder.transcoded
        }
        val row = pickedVideo()

        // When
        val stopped = runCatching { preparer().prepare(row) }.exceptionOrNull()

        // Then
        assertTrue("stopped, not $stopped", stopped is CancellationException)
        assertEquals(3, checks)
        assertNotNull(transcoder.stoppedBy.singleOrNull())
        assertNothingSent(keepsFileName = true)
    }

    @Test
    fun `should not start the transcode once the session ended during the probe`() = runTest {
        // Given - the lock deadline passes while the probe reads
        val ending = object : VideoTranscoder by transcoder {
            override suspend fun probe(source: String): VideoProbeOutcome = transcoder.probe(source).also { usable = false }
        }
        val files = AttachmentFileStore({ emptyList() }, StandardTestDispatcher(testScheduler), { noBackupDir })
        val preparer = ItemPreparer(store, sources, files, cipher, ImageReencoder(), Thumbnailer(), ending, { usable }, FixedMediaQuality(), StandardTestDispatcher(testScheduler))
        val row = pickedVideo()

        // When
        val stopped = runCatching { preparer.prepare(row) }.exceptionOrNull()

        // Then
        assertTrue("stopped, not $stopped", stopped is CancellationException)
        assertEquals(listOf(SOURCE), transcoder.probes)
        assertEquals(emptyList<Triple<String, File, VideoProbe>>(), transcoder.transcodes)
        assertNothingSent(keepsFileName = true)
    }

    // this device's own copy

    @Test
    fun `should encrypt this device's own copy of a video as it is, without transcoding it again`() = runTest {
        // Given - the copy of a video sent before, past its replay window
        val video = TestMp4.streamableVideo()
        val copy = sealObject(video, key = ByteArray(32) { 6 })
        File(File(noBackupDir, "attachments").apply { mkdirs() }, "copy.nyxb").writeBytes(copy.bytes)
        val row = testItem(ITEM_ID, MESSAGE_ID, TransferState.PREPARING, size = copy.size, paddedSize = copy.paddedSize, sourceUri = "copy.nyxb", blobKey = copy.key)
            .copy(kind = "VIDEO", mediaType = "video/mp4", filename = null, width = 720, height = 1_280, durationMs = 7_400)
        database.attachmentDao().insertAttachments(listOf(row))

        // When
        val stored = (preparer().prepare(row) as PrepareOutcome.Prepared).item

        // Then - the same bytes under a new key, its size and length kept, nothing probed or transcoded
        assertArrayEquals(video, decrypt(stored))
        assertEquals(Triple(720, 1_280, 7_400L), Triple(stored.width, stored.height, stored.durationMs))
        assertEquals(emptyList<String>(), transcoder.probes)
        assertEquals(emptyList<Triple<String, File, VideoProbe>>(), transcoder.transcodes)
    }

    // the media quality

    @Test
    fun `should transcode at the quality Settings holds, standard by default`() = runTest {
        // Given
        val row = pickedVideo()

        // When
        preparer().prepare(row)

        // Then
        assertEquals(listOf(MediaQuality.STANDARD), transcoder.qualities)
    }

    @Test
    fun `should transcode at HD when Settings holds HD, still into tmp and still checked`() = runTest {
        // Given
        val row = pickedVideo()

        // When
        val outcome = preparer(FixedMediaQuality(MediaQuality.HD)).prepare(row)

        // Then - the item is prepared as at standard, its plaintext gone from tmp/
        assertEquals(listOf(MediaQuality.HD), transcoder.qualities)
        assertTrue(outcome is PrepareOutcome.Prepared)
        assertEquals(emptyList<String>(), tmpFiles())
    }

    @Test
    fun `should transcode a whistle thread's video at standard whatever Settings holds, and not read it`() = runTest {
        // Given
        database.conversationDao().insertConversation(testConversation(id = "whistle-1", type = ConversationType.WHISTLE))
        database.messageDao().insertMessage(testMessage("whistle-message-1", conversationId = "whistle-1").copy(type = MessageType.VIDEO.name))
        sources.add(SOURCE, ByteArray(4_096) { 1 }, mediaType = "video/mp4", name = "clip.mp4")
        val row = testItem(ITEM_ID, "whistle-message-1", TransferState.PREPARING, size = 4_096, sourceUri = SOURCE)
            .copy(kind = "VIDEO", mediaType = "video/mp4", filename = null)
        database.attachmentDao().insertAttachments(listOf(row))
        val quality = FixedMediaQuality(MediaQuality.HD)

        // When
        preparer(quality).prepare(row)

        // Then
        assertEquals(listOf(MediaQuality.STANDARD), transcoder.qualities)
        assertEquals(0, quality.reads)
    }

    @Test
    fun `should not read the media quality once the session ended during the probe`() = runTest {
        // Given - the lock deadline passes while the probe reads
        val ending = object : VideoTranscoder by transcoder {
            override suspend fun probe(source: String): VideoProbeOutcome = transcoder.probe(source).also { usable = false }
        }
        val files = AttachmentFileStore({ emptyList() }, StandardTestDispatcher(testScheduler), { noBackupDir })
        val quality = FixedMediaQuality(MediaQuality.HD)
        val preparer = ItemPreparer(store, sources, files, cipher, ImageReencoder(), Thumbnailer(), ending, { usable }, quality, StandardTestDispatcher(testScheduler))
        val row = pickedVideo()

        // When
        val stopped = runCatching { preparer.prepare(row) }.exceptionOrNull()

        // Then
        assertTrue("stopped, not $stopped", stopped is CancellationException)
        assertEquals(0, quality.reads)
        assertEquals(emptyList<MediaQuality>(), transcoder.qualities)
    }
}

package com.nyx.nyxchat.data.attachments.media

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.Metadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.container.MdtaMetadataEntry
import androidx.media3.container.Mp4LocationData
import androidx.media3.container.Mp4OrientationData
import androidx.media3.container.Mp4TimestampData
import androidx.media3.container.XmpData
import androidx.media3.muxer.BufferInfo
import androidx.media3.muxer.Muxer
import androidx.media3.transformer.InAppMp4Muxer
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.attachment.model.MediaQuality
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowMediaMetadataRetriever
import org.robolectric.shadows.util.DataSource
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicInteger

/**
 * [TransformerVideoTranscoder] (`docs/protocols/attachments.md`, "On the device", the video row): the probe that refuses more
 * than 15 minutes before anything is transcoded, and the muxer every transcode writes through.
 *
 * The muxer is Media3's own `InAppMp4Muxer`, configured as the transcoder configures it and driven
 * here as Transformer's `MuxerWrapper` drives it: the tracks the encoders hand over, then every
 * metadata entry of the input's formats, a camera's creation time, location, XMP and capture keys
 * included. Video encoding needs OpenGL and codecs, which Robolectric does not have, so no frame
 * is transcoded on the JVM: a real Transformer is started on the transcoder's looper with the
 * transcoder's configuration and stopped there, by a checkpoint and by a cancellation, while its
 * pipeline waits for a codec. The device checklist covers a real transcode.
 */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class TransformerVideoTranscoderTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val context get() = RuntimeEnvironment.getApplication()

    private fun transcoder() = TransformerVideoTranscoder(context, Dispatchers.Unconfined, pollIntervalMs = 10)

    // the metadata provider

    @Test
    fun `should leave exactly one entry for the muxer, Mp4TimestampData(0, 0), whatever the input carried`() {
        // Given - what a camera recording's formats carry, as MuxerWrapper hands it on
        val entries: MutableSet<Metadata.Entry> = linkedSetOf(*cameraEntries().toTypedArray())

        // When
        ZeroTimestampMetadata.updateMetadataEntries(entries)

        // Then
        assertEquals(setOf<Metadata.Entry>(Mp4TimestampData(0, 0)), entries)
    }

    @Test
    fun `should add Mp4TimestampData(0, 0) to an input that carried nothing`() {
        val entries = linkedSetOf<Metadata.Entry>()

        ZeroTimestampMetadata.updateMetadataEntries(entries)

        assertEquals(setOf<Metadata.Entry>(Mp4TimestampData(0, 0)), entries)
    }

    // the muxer

    @Test
    fun `should write every container time zero, no udta, meta or uuid, and the moov before the mdat`() {
        // Given / When - an H.264 and an AAC track, with everything a camera's input carries
        val bytes = mux(TransformerVideoTranscoder.muxerFactory(), cameraEntries())

        // Then - the times
        assertEquals(listOf(0L to 0L), TestMp4.times(bytes, "mvhd"))
        assertEquals(listOf(0L to 0L, 0L to 0L), TestMp4.times(bytes, "tkhd"))
        assertEquals(listOf(0L to 0L, 0L to 0L), TestMp4.times(bytes, "mdhd"))
        // ...no metadata box anywhere
        val types = TestMp4.boxes(bytes).map { it.type }
        assertTrue("$types", types.none { it == "udta" || it == "meta" || it == "uuid" })
        assertTrue("$types", "avc1" in types && "mp4a" in types)
        // ...the streamable layout: the moov first, then what is left of its reserve, then the samples
        assertEquals(listOf("ftyp", "moov", "free", "mdat"), TestMp4.boxes(bytes).filter { '/' !in it.path }.map { it.type })
        // ...and the guard passes it
        assertEquals(GuardResult.Clean, ContainerMetadataGuard.checkMp4(write(bytes)))
    }

    @Test
    fun `should keep the camera's creation time and location with Transformer's default muxer, which the guard refuses`() {
        // Given / When - InAppMp4Muxer as Transformer's DefaultMuxer builds it in 1.11.1: no provider
        val bytes = mux(InAppMp4Muxer.Factory(), cameraEntries())

        // Then - this is why the transcoder brings its own provider
        assertNotEquals(listOf(0L to 0L), TestMp4.times(bytes, "mvhd"))
        assertTrue(TestMp4.boxes(bytes).any { it.type == "udta" })
        assertTrue(ContainerMetadataGuard.checkMp4(write(bytes)) is GuardResult.Rejected)
    }

    @Test
    fun `should refuse the muxer's own output once a time in it is patched`() {
        val bytes = mux(TransformerVideoTranscoder.muxerFactory(), cameraEntries())

        val cases = mapOf(
            "mvhd creation" to TestMp4.withCreationTime(bytes, "mvhd", 3_900_000_000),
            "video tkhd modification" to TestMp4.withModificationTime(bytes, "tkhd", 1, index = 0),
            "audio tkhd creation" to TestMp4.withCreationTime(bytes, "tkhd", 1, index = 1),
            "video mdhd creation" to TestMp4.withCreationTime(bytes, "mdhd", 7, index = 0),
            "audio mdhd modification" to TestMp4.withModificationTime(bytes, "mdhd", 7, index = 1),
        )
        for ((case, patched) in cases) {
            val result = ContainerMetadataGuard.checkMp4(write(patched))

            assertTrue("$case: $result", result is GuardResult.Rejected && result.found.endsWith(" time"))
        }
    }

    // the probe

    @Test
    fun `should read the coded size, the rotation and the length of a picked video`() = runTest {
        // Given
        val uri = video(width = 1_920, height = 1_080, rotation = 90, durationMs = 61_500)

        // When
        val probed = transcoder().probe(uri.toString())

        // Then
        assertEquals(VideoProbeOutcome.Probed(VideoProbe(1_920, 1_080, 90, 61_500)), probed)
        val video = (probed as VideoProbeOutcome.Probed).video
        assertEquals(1_080 to 1_920, video.displayWidth to video.displayHeight)
    }

    @Test
    fun `should refuse a video over 15 minutes, and take one of exactly 15`() = runTest {
        val over = video(durationMs = 900_001)
        val exactly = video(durationMs = 900_000, name = "exactly")

        assertEquals(VideoProbeOutcome.Refused(VideoRefusal.TOO_LONG), transcoder().probe(over.toString()))
        assertTrue(transcoder().probe(exactly.toString()) is VideoProbeOutcome.Probed)
    }

    @Test
    fun `should refuse what has no video track, or no size, rotation or length that reads`() = runTest {
        val cases = mapOf(
            "audio only" to video(hasVideo = "no", name = "audio"),
            "no width" to video(width = null, name = "no-width"),
            "zero height" to video(height = 0, name = "zero-height"),
            "no length" to video(durationMs = null, name = "no-length"),
            "a slanted rotation" to video(rotation = 45, name = "slanted"),
            "nothing at all" to Uri.parse("content://media/picker/0/com.android.providers.media.photopicker/media/404"),
        )
        for ((case, uri) in cases) {
            assertEquals(case, VideoProbeOutcome.Refused(VideoRefusal.FAILED), transcoder().probe(uri.toString()))
        }
    }

    @Test
    fun `should refuse a source the retriever cannot open`() = runTest {
        val uri = Uri.parse("content://media/picker/0/com.android.providers.media.photopicker/media/13")
        ShadowMediaMetadataRetriever.addException(DataSource.toDataSource(context, uri), IllegalArgumentException("setDataSource failed"))

        assertEquals(VideoProbeOutcome.Refused(VideoRefusal.FAILED), transcoder().probe(uri.toString()))
    }

    @Test
    fun `should refuse a probe it is given over 15 minutes without starting a transcode`() = runTest {
        val output = File(folder.newFolder("tmp"), "out.mp4")

        val outcome = transcoder().transcode("content://media/1", output, VideoProbe(1_280, 720, 0, 900_001), MediaQuality.STANDARD) { error("no checkpoint without a transcode") }

        assertEquals(TranscodeOutcome.Failed(VideoRefusal.TOO_LONG), outcome)
        assertTrue(!output.exists())
    }

    // stopping a real Transformer

    @Test
    fun `should cancel the Transformer and delete its output when a checkpoint stops the transcode`() {
        // Given - a real MP4 to transcode; with no codec on the JVM, the export runs on and on
        val input = Uri.fromFile(File(folder.newFolder(), "input.mp4").apply { writeBytes(mux(TransformerVideoTranscoder.muxerFactory(), emptyList())) })
        val output = File(folder.newFolder("tmp"), "out.mp4")
        val checks = AtomicInteger()

        // When - the session ends on the fifth checkpoint
        val stopped = runCatching {
            runBlocking {
                withTimeout(STOP_TIMEOUT_MS) {
                    transcoder().transcode(input.toString(), output, VideoProbe(1_280, 720, 0, 1_000), MediaQuality.STANDARD) {
                        if (checks.incrementAndGet() == 5) throw CancellationException("Session not usable")
                    }
                }
            }
        }.exceptionOrNull()

        // Then - the checkpoint's exception goes on, the output is gone, and so are the
        // transcoder's looper and the Transformer's own thread, which only a cancel ends this soon
        assertEquals("Session not usable", (stopped as CancellationException).message)
        assertEquals(5, checks.get())
        assertFalse(output.exists())
        assertThreadsEnd()
    }

    @Test
    fun `should cancel the Transformer and delete its output when the caller is cancelled`() {
        // Given
        val input = Uri.fromFile(File(folder.newFolder(), "input.mp4").apply { writeBytes(mux(TransformerVideoTranscoder.muxerFactory(), emptyList())) })
        val output = File(folder.newFolder("tmp"), "out.mp4")
        val checks = AtomicInteger()

        // When - the pass is cancelled while the export runs
        val stopped = runCatching {
            runBlocking {
                val transcoding = async(Dispatchers.Default) { transcoder().transcode(input.toString(), output, VideoProbe(1_280, 720, 0, 1_000), MediaQuality.STANDARD) { checks.incrementAndGet() } }
                withTimeout(STOP_TIMEOUT_MS) { while (checks.get() < 3) delay(5) }
                transcoding.cancel()
                transcoding.await()
            }
        }.exceptionOrNull()

        // Then
        assertTrue("stopped, not $stopped", stopped is CancellationException)
        assertFalse(output.exists())
        assertThreadsEnd()
    }

    /** The transcoder's looper and Transformer's internal thread are gone, within a second. */
    private fun assertThreadsEnd() {
        val names = setOf("VideoTranscoder", "Transformer:Internal")
        val deadline = System.currentTimeMillis() + 1_000
        while (System.currentTimeMillis() < deadline && Thread.getAllStackTraces().keys.any { it.isAlive && it.name in names }) Thread.sleep(10)
        assertEquals(emptyList<String>(), Thread.getAllStackTraces().keys.filter { it.isAlive && it.name in names }.map { it.name })
    }

    // finishing a completed export

    @Test
    fun `should finish an export whose moov Media3 wrote after the samples with the moov first, and read the output back`() = runTest {
        // Given - an output with its moov after its samples, as Media3 leaves one that outgrew its reserve
        val output = TestRecordings.muxMoovLast(File(folder.newFolder("tmp"), "out.mp4"), seconds = 10, fps = 30)
        assertEquals(listOf("ftyp", "mdat", "moov"), TestMp4.topLevel(output.readBytes()))
        val samples = TestMp4.samples(output.readBytes())
        readsBack(output, width = 720, height = 1_280, durationMs = 10_000)

        // When
        val outcome = transcoder().finish(output) {}

        // Then - the moov first, every sample where it says, and the size and length read back
        assertEquals(TranscodeOutcome.Transcoded(720, 1_280, 10_000), outcome)
        assertEquals(listOf("ftyp", "moov", "mdat"), TestMp4.topLevel(output.readBytes()))
        assertEquals(samples.map { track -> track.map { it.toList() } }, TestMp4.samples(output.readBytes()).map { track -> track.map { it.toList() } })
    }

    @Test
    fun `should fail an export whose moov does not move ahead of its samples`() = runTest {
        // Given - a box after the moov, which Media3 never writes
        val output = File(folder.newFolder("tmp"), "out.mp4")
        val bytes = TestMp4.concat(TestRecordings.muxMoovLast(output, seconds = 1, fps = 30).readBytes(), TestMp4.box("free", ByteArray(8)))
        output.writeBytes(bytes)
        readsBack(output, width = 1_280, height = 720, durationMs = 1_000)

        assertEquals(TranscodeOutcome.Failed(VideoRefusal.FAILED), transcoder().finish(output) {})
    }

    @Test
    fun `should stop moving the moov when a checkpoint throws or the caller is cancelled`() = runTest {
        // A checkpoint that throws
        val stopped = TestRecordings.muxMoovLast(File(folder.newFolder(), "out.mp4"), seconds = 10, fps = 30)
        val thrown = runCatching { transcoder().finish(stopped) { throw CancellationException("Session not usable") } }.exceptionOrNull()
        assertEquals("Session not usable", thrown?.message)

        // A caller cancelled while the samples move, its checkpoint passing: 300 frames of 4 KiB
        // move in two pieces, and the second is not moved
        val cancelled = TestRecordings.muxMoovLast(File(folder.newFolder(), "out.mp4"), seconds = 10, fps = 30, frameBytes = 4_096)
        var checks = 0
        val finishing = async {
            transcoder().finish(cancelled) {
                checks++
                coroutineContext.cancel()
            }
        }
        val cancellation = runCatching { finishing.await() }.exceptionOrNull()
        assertTrue("stopped, not $cancellation", cancellation is CancellationException)
        assertEquals(1, checks)
    }

    /** What the platform retriever reads back from [output]. */
    private fun readsBack(output: File, width: Int, height: Int, durationMs: Long) {
        val source = DataSource.toDataSource(output.path)
        ShadowMediaMetadataRetriever.addMetadata(source, MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO, "yes")
        ShadowMediaMetadataRetriever.addMetadata(source, MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH, "$width")
        ShadowMediaMetadataRetriever.addMetadata(source, MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT, "$height")
        ShadowMediaMetadataRetriever.addMetadata(source, MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION, "0")
        ShadowMediaMetadataRetriever.addMetadata(source, MediaMetadataRetriever.METADATA_KEY_DURATION, "$durationMs")
    }

    // the first frame

    @Test
    fun `should hand over the output's first frame, and nothing when none decodes`() = runTest {
        val output = folder.newFile("out.mp4")
        val frame = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888)
        ShadowMediaMetadataRetriever.addFrame(output.path, 0, frame)

        assertSame(frame, (transcoder().firstFrame(output) as BitmapRaster).bitmap)
        assertNull(transcoder().firstFrame(folder.newFile("other.mp4")))
    }

    /** A picked video the platform retriever reads with these keys; a null leaves the key out. */
    private fun video(width: Int? = 1_280, height: Int? = 720, rotation: Int? = 0, durationMs: Long? = 7_400, hasVideo: String = "yes", name: String = "video"): Uri {
        val uri = Uri.parse("content://media/picker/0/com.android.providers.media.photopicker/media/$name")
        val source = DataSource.toDataSource(context, uri)
        ShadowMediaMetadataRetriever.addMetadata(source, MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO, hasVideo)
        width?.let { ShadowMediaMetadataRetriever.addMetadata(source, MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH, "$it") }
        height?.let { ShadowMediaMetadataRetriever.addMetadata(source, MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT, "$it") }
        rotation?.let { ShadowMediaMetadataRetriever.addMetadata(source, MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION, "$it") }
        durationMs?.let { ShadowMediaMetadataRetriever.addMetadata(source, MediaMetadataRetriever.METADATA_KEY_DURATION, "$it") }
        return uri
    }

    /** What the formats of a phone camera's recording carry, by Media3's MP4 extractor. */
    private fun cameraEntries(): List<Metadata.Entry> = listOf(
        Mp4TimestampData(3_900_000_000, 3_900_000_000),
        Mp4LocationData(48.8577f, 2.2950f),
        XmpData("<x:xmpmeta xmlns:x=\"adobe:ns:meta/\"/>".toByteArray()),
        MdtaMetadataEntry(MdtaMetadataEntry.KEY_ANDROID_CAPTURE_FPS, ByteBuffer.allocate(4).putFloat(30f).array(), MdtaMetadataEntry.TYPE_INDICATOR_FLOAT32),
        MdtaMetadataEntry("com.android.manufacturer", "Google".toByteArray(), MdtaMetadataEntry.TYPE_INDICATOR_STRING),
        Mp4OrientationData(90),
    )

    /**
     * Drives a muxer from [factory] as Transformer's MuxerWrapper does: the tracks, then [entries],
     * then the samples, a second of 30 frames and 47 AAC frames interleaved; the file it wrote.
     */
    private fun mux(factory: Muxer.Factory, entries: List<Metadata.Entry>): ByteArray {
        val file = File(folder.newFolder(), "out.mp4")
        val muxer = factory.create(file.path)
        val video = muxer.addTrack(TestH264.videoFormat())
        val audio = muxer.addTrack(TestH264.audioFormat())
        entries.forEach { muxer.addMetadataEntry(it) }
        var audioFrame = 0
        for (frame in 0 until 30) {
            val timeUs = frame * 33_333L
            val sample = TestH264.sample(400, keyFrame = frame == 0)
            muxer.writeSampleData(video, ByteBuffer.wrap(sample), BufferInfo(timeUs, sample.size, if (frame == 0) C.BUFFER_FLAG_KEY_FRAME else 0))
            while (audioFrame * 21_333L <= timeUs) {
                val aac = ByteArray(96) { 0x21 }
                muxer.writeSampleData(audio, ByteBuffer.wrap(aac), BufferInfo(audioFrame * 21_333L, aac.size, C.BUFFER_FLAG_KEY_FRAME))
                audioFrame++
            }
        }
        muxer.close()
        return file.readBytes()
    }

    private fun write(bytes: ByteArray): File = folder.newFile().apply { writeBytes(bytes) }

    private companion object {
        /** Well before the muxer's own 10-second watchdog would fail the stalled export. */
        const val STOP_TIMEOUT_MS = 5_000L
    }
}

package com.nyx.nyxchat.desktop.media

import com.nyx.nyxchat.data.attachments.media.ContainerMetadataGuard
import com.nyx.nyxchat.data.attachments.media.GuardResult
import com.nyx.nyxchat.data.attachments.media.TranscodeOutcome
import com.nyx.nyxchat.data.attachments.media.VideoEncodingPlan
import com.nyx.nyxchat.data.attachments.media.VideoProbe
import com.nyx.nyxchat.data.attachments.media.VideoProbeOutcome
import com.nyx.nyxchat.data.attachments.media.VideoRefusal
import com.nyx.nyxchat.data.attachments.media.video.Mp4VideoReader
import com.nyx.nyxchat.data.attachments.media.video.RandomBytes
import com.nyx.nyxchat.domain.attachment.model.MediaQuality
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assume.assumeTrue
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Sending a video on macOS: AVFoundation in the real sandbox, from the fixtures the receive tests use. */
class DesktopVideoTranscoderTest {
    private val root = Files.createTempDirectory("video-send").toFile()
    private val tmp = File(root, "tmp").apply { mkdirs() }
    private val transcoder = DesktopVideoTranscoder(DesktopVideo("Mac OS X", File(root, "decode")), Dispatchers.IO)

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun source(name: String): String {
        assumeTrue(System.getProperty("os.name").startsWith("Mac"))
        val bytes = checkNotNull(DesktopVideoTranscoderTest::class.java.getResourceAsStream("/video/$name")) { name }.use { it.readBytes() }
        return File(root, name).apply { writeBytes(bytes) }.toURI().toString()
    }

    private fun probed(uri: String): VideoProbe = assertIs<VideoProbeOutcome.Probed>(runBlocking { transcoder.probe(uri) }).video

    private fun send(uri: String, output: File = File(tmp, "out.mp4"), checkpoint: () -> Unit = {}): TranscodeOutcome = runBlocking { transcoder.transcode(uri, output, probed(uri), MediaQuality.STANDARD, checkpoint) }

    @Test
    fun `a probe reads the size, the turn and the length of a clip that is not an MP4`() {
        val video = probed(source("hevc.mov"))

        assertEquals(320 to 240, video.width to video.height)
        assertEquals(0, video.rotationDegrees)
        assertTrue(video.durationMs in 1_900..2_100, "${video.durationMs} ms")
    }

    @Test
    fun `a HEVC clip comes out as an MP4 the guard passes, moov first, at the size and rate of the plan`() {
        val uri = source("hevc.mov")
        val output = File(tmp, "out.mp4")

        val sent = assertIs<TranscodeOutcome.Transcoded>(send(uri, output))

        assertEquals(GuardResult.Clean, ContainerMetadataGuard.checkMp4(output))
        assertEquals("moov", String(output.readBytes().copyOfRange(ftypSize(output) + 4, ftypSize(output) + 8), Charsets.ISO_8859_1))
        assertEquals(320 to 240, sent.width to sent.height)
        assertTrue(sent.durationMs in 1_900..2_100, "${sent.durationMs} ms")
        val rate = output.length() * 8_000 / sent.durationMs
        assertTrue(rate <= VideoEncodingPlan.videoBitRate(sent.durationMs, MediaQuality.STANDARD) + VideoEncodingPlan.AUDIO_BIT_RATE * 2, "$rate bit/s")
        assertNotNull(runBlocking { transcoder.firstFrame(output) }).use { assertEquals(320 to 240, it.width to it.height) }
        assertEquals(listOf("out.mp4"), tmp.list()?.toList())
    }

    @Test
    fun `a portrait clip reads back portrait`() {
        val sent = assertIs<TranscodeOutcome.Transcoded>(send(source("rotated90.mp4")))

        assertEquals(240 to 320, sent.width to sent.height)
    }

    @Test
    fun `a clip with no sound is sent without any`() {
        val output = File(tmp, "out.mp4")

        assertIs<TranscodeOutcome.Transcoded>(send(source("silent.mp4"), output))

        assertEquals(null, RandomBytes.of(output).use { Mp4VideoReader.read(it) }.audio)
    }

    @Test
    fun `a stop leaves nothing in tmp`() {
        val uri = source("base.mp4")
        var calls = 0

        assertFailsWith<CancellationException> { send(uri) { if (++calls > 0) throw CancellationException("stopped") } }

        assertEquals(emptyList(), tmp.list()?.toList())
    }

    @Test
    fun `a file that is not a video is refused`() {
        val file = File(root, "note.txt").apply { writeText("hello") }

        assertIs<VideoProbeOutcome.Refused>(runBlocking { transcoder.probe(file.toURI().toString()) })
    }

    @Test
    fun `a clip whose header says sixteen minutes is too long`() {
        val long = File(root, "long.mp4").apply { writeBytes(lengthened(checkNotNull(DesktopVideoTranscoderTest::class.java.getResourceAsStream("/video/silent.mp4")).use { it.readBytes() })) }
        assumeTrue(System.getProperty("os.name").startsWith("Mac"))

        val outcome = runBlocking { transcoder.probe(long.toURI().toString()) }

        assertEquals(VideoProbeOutcome.Refused(VideoRefusal.TOO_LONG), outcome)
    }

    private fun ftypSize(file: File): Int = ByteBuffer.wrap(file.readBytes(), 0, 4).int

    /** [mp4] with the duration of its mvhd, tkhd and mdhd raised to sixteen minutes; its samples stay two seconds. */
    private fun lengthened(mp4: ByteArray): ByteArray {
        val bytes = mp4.copyOf()
        val buffer = ByteBuffer.wrap(bytes)
        for ((type, timescaleAt, durationAt) in listOf(Triple("mvhd", 20, 24), Triple("tkhd", -1, 28), Triple("mdhd", 20, 24))) {
            val box = String(bytes, Charsets.ISO_8859_1).indexOf(type) - 4
            val content = box + 8
            val scale = if (timescaleAt < 0) buffer.getInt(String(bytes, Charsets.ISO_8859_1).indexOf("mvhd") + 16) else buffer.getInt(box + timescaleAt)
            buffer.putInt(content + (durationAt - 8), scale * SIXTEEN_MINUTES_S)
        }
        return bytes
    }

    private companion object {
        const val SIXTEEN_MINUTES_S = 16 * 60
    }
}

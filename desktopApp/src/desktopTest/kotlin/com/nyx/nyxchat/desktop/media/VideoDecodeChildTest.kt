package com.nyx.nyxchat.desktop.media

import com.nyx.nyxchat.data.attachments.media.video.AudioConfig
import com.nyx.nyxchat.data.attachments.media.video.DecodeConfig
import com.nyx.nyxchat.data.attachments.media.video.DecodeFailure
import com.nyx.nyxchat.data.attachments.media.video.DecodeOutput
import com.nyx.nyxchat.data.attachments.media.video.MediaDecodeSession
import com.nyx.nyxchat.data.attachments.media.video.Mp4VideoReader
import com.nyx.nyxchat.data.attachments.media.video.RandomBytes
import org.junit.After
import org.junit.Assume.assumeTrue
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The decode child on macOS, in the real sandbox: VideoToolbox for the pictures, AudioToolbox for the sound. */
class VideoDecodeChildTest {
    private val workDir = Files.createTempDirectory("video-child").toFile()
    private val video = DesktopVideo("Mac OS X", workDir)
    private val sessions = mutableListOf<MediaDecodeSession>()

    @After
    fun tearDown() {
        sessions.forEach { it.close() }
        workDir.deleteRecursively()
    }

    private class Decoded(val frames: List<DecodeOutput.Frame>, val sound: List<DecodeOutput.Pcm>, val failure: DecodeFailure?)

    private fun fixture(name: String): ByteArray = checkNotNull(VideoDecodeChildTest::class.java.getResourceAsStream("/video/$name")) { name }.use { it.readBytes() }

    private fun opened(config: DecodeConfig): MediaDecodeSession {
        assumeTrue(System.getProperty("os.name").startsWith("Mac"))
        return video.newSession().also {
            sessions += it
            it.open(config)
        }
    }

    private fun configOf(name: String, maxEdge: Int = 1_920, sound: Boolean = true): Pair<DecodeConfig, Mp4VideoReaderResult> {
        val bytes = RandomBytes.of(fixture(name))
        val movie = Mp4VideoReader.read(bytes)
        val track = movie.video
        val audio = movie.audio?.takeIf { sound }?.let { AudioConfig(it.config, it.sampleRate, it.channels) }
        return DecodeConfig(track.sps, track.pps, track.nalLengthSize, track.codedWidth, track.codedHeight, maxEdge, audio) to Mp4VideoReaderResult(bytes, movie)
    }

    private class Mp4VideoReaderResult(val bytes: RandomBytes, val movie: com.nyx.nyxchat.data.attachments.media.video.Mp4Video)

    private fun unit(source: RandomBytes, offset: Long, size: Int) = ByteArray(size).also { source.read(offset, it, 0, size) }

    /** Submits every access unit of [name] after a reset to epoch 1, drains, and collects everything the child hands back. */
    private fun decode(name: String, maxEdge: Int = 1_920, damage: (ByteArray) -> ByteArray = { it }): Decoded {
        val (config, parsed) = configOf(name, maxEdge)
        val session = opened(config)
        val samples = parsed.movie.video.samples
        session.reset(1)
        val feeder = Thread {
            for (index in 0 until samples.count) session.submitVideo(1, samples.ptsUs[index], damage(unit(parsed.bytes, samples.offsets[index], samples.sizes[index])))
            parsed.movie.audio?.samples?.let { sound -> for (index in 0 until sound.count) session.submitAudio(1, sound.ptsUs[index], unit(parsed.bytes, sound.offsets[index], sound.sizes[index])) }
            session.drain(1)
        }.apply { isDaemon = true }
        feeder.start()
        val frames = mutableListOf<DecodeOutput.Frame>()
        val pcm = mutableListOf<DecodeOutput.Pcm>()
        val deadline = System.nanoTime() + TIMEOUT_NS
        while (System.nanoTime() < deadline) {
            when (val output = session.poll(100)) {
                is DecodeOutput.Frame -> frames += output
                is DecodeOutput.Pcm -> pcm += output
                is DecodeOutput.Drained -> return Decoded(frames, pcm, null)
                is DecodeOutput.Failed -> return Decoded(frames, pcm, output.reason)
                else -> Unit
            }
        }
        error("The child answered neither a drain nor a failure")
    }

    private fun brightness(frame: DecodeOutput.Frame): Double = frame.bgra.indices.filter { it % 4 != 3 }.sumOf { frame.bgra[it].toInt() and 0xFF } / (frame.width * frame.height * 3.0)

    @Test
    fun `a fixture decodes to every frame, at its size, with a picture in it`() {
        val decoded = decode("base.mp4")

        assertEquals(null, decoded.failure)
        assertEquals(50, decoded.frames.size)
        assertEquals(List(50) { it * 40_000L }, decoded.frames.map { it.ptsUs }.sorted())
        assertEquals(320 to 240, decoded.frames.first().width to decoded.frames.first().height)
        assertTrue(brightness(decoded.frames.first()) > 20, "The first frame is black")
    }

    @Test
    fun `a video with B-frames decodes to all its frames, handed back in decode order`() {
        val decoded = decode("bframes.mp4")

        assertEquals(null, decoded.failure)
        assertEquals(List(50) { it * 40L }, decoded.frames.map { it.ptsUs / 1_000 }.sorted())
    }

    @Test
    fun `a video larger than the longest edge asked for comes back scaled down`() {
        val decoded = decode("base.mp4", maxEdge = 160)

        assertEquals(50, decoded.frames.size)
        assertEquals(160 to 120, decoded.frames.first().width to decoded.frames.first().height)
    }

    @Test
    fun `the sound of a video decodes to about its length of 16-bit stereo, and is not silence`() {
        val decoded = decode("base.mp4")

        val bytes = decoded.sound.sumOf { it.samples.size }
        assertTrue(bytes in 330_000..375_000, "$bytes bytes of sound for 2 s of 44.1 kHz stereo")
        assertTrue(decoded.sound.any { pcm -> pcm.samples.any { it.toInt() != 0 } })
    }

    @Test
    fun `an access unit cut short fails the session and does not crash the app`() {
        val decoded = decode("base.mp4") { it.copyOf(minOf(it.size, 30)) }

        assertEquals(DecodeFailure.DECODER, decoded.failure)
    }

    @Test
    fun `an access unit of an earlier epoch is dropped by the child`() {
        val (config, parsed) = configOf("base.mp4", sound = false)
        val session = opened(config)
        val samples = parsed.movie.video.samples
        session.reset(2)

        session.submitVideo(1, 0, unit(parsed.bytes, samples.offsets[0], samples.sizes[0]))
        session.drain(2)

        assertIs<DecodeOutput.Drained>(generateSequence { session.poll(5_000) }.first())
    }

    private companion object {
        const val TIMEOUT_NS = 60_000_000_000L
    }
}

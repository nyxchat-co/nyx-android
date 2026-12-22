package com.nyx.nyxchat.data.attachments.media.video

import com.nyx.nyxchat.data.attachments.media.GuardResult
import com.nyx.nyxchat.data.attachments.media.Mp4Scrub
import com.nyx.nyxchat.data.attachments.media.VideoProbeOutcome
import com.nyx.nyxchat.domain.attachment.model.VideoSupport
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/** [LinuxVideo] on the system's own `ffmpeg`: plain here, and inside the real bubblewrap isolation where `NYX_TEST_BWRAP=1`, as in CI. */
class LinuxVideoTest {
    private val folder = Files.createTempDirectory("linux-video").toFile()

    @Before
    fun available() {
        SystemFfmpegSupport.assumeAvailable()
        if (SystemFfmpegSupport.underBwrap) assumeTrue(System.getProperty("os.name").startsWith("Linux"))
    }

    @After
    fun clean() {
        folder.deleteRecursively()
    }

    private fun video(): LinuxVideo = if (SystemFfmpegSupport.underBwrap) {
        LinuxVideo(File(folder, "decode"))
    } else {
        LinuxVideo(File(folder, "decode"), SystemFfmpegSupport.directoryForTests()) { _ -> { command, _ -> command } }
    }

    private fun fixture(name: String): File = File(folder, name).also { it.writeBytes(VideoFixtures.bytes(name)) }

    @Test
    fun `a system with H264 codecs is found to play and to send`() {
        val support = video().support()

        assertEquals(VideoSupport.FULL, support)
    }

    @Test
    fun `a picked file is probed for its size, turn and length`() {
        val probed = video().probe(fixture("rotated90.mp4"))

        probed as VideoProbeOutcome.Probed
        assertEquals(320 to 240, probed.video.width to probed.video.height)
        assertEquals(90, probed.video.rotationDegrees)
        assertTrue(probed.video.durationMs in 1_900..2_200)
    }

    @Test
    fun `a transcode makes an MP4 the guard accepts at the size and bitrate asked for`() {
        val video = video()
        video.support()
        val source = fixture("base.mp4")
        val work = File(folder, "transcode-1").also { it.mkdirs() }

        val process = video.startTranscode(source, work, 160, 120, 300_000)
        assertTrue(process.waitFor(60, TimeUnit.SECONDS))
        assertEquals(0, process.exitValue())
        val output = File(work, LinuxVideo.OUTPUT_NAME)

        assertEquals(GuardResult.Clean, Mp4Scrub.scrub(output) { })
        val movie = Mp4VideoReader.read(RandomBytes.of(output))
        assertEquals(160 to 120, movie.video.codedWidth to movie.video.codedHeight)
        assertTrue(movie.audio != null)
        assertTrue(movie.durationMs in 1_900..2_300)
    }

    @Test
    fun `the session of the system plays a fixture to its end`() {
        val bytes = VideoFixtures.bytes("base.mp4")
        val movie = Mp4VideoReader.read(RandomBytes.of(bytes))
        val session = video().newSession()
        session.open(DecodeConfig(movie.video.sps, movie.video.pps, movie.video.nalLengthSize, 320, 240, 320, null))
        session.reset(1)
        val source = RandomBytes.of(bytes)
        val samples = movie.video.samples
        for (i in 0 until samples.count) session.submitVideo(1, samples.ptsUs[i], ByteArray(samples.sizes[i]).also { source.read(samples.offsets[i], it, 0, it.size) })
        session.drain(1)
        var frames = 0
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        loop@ while (System.nanoTime() < deadline) {
            when (session.poll(50)) {
                is DecodeOutput.Frame -> frames++
                is DecodeOutput.Drained -> break@loop
                is DecodeOutput.Failed -> break@loop
                else -> Unit
            }
        }
        session.close()

        assertEquals(samples.count, frames)
    }
}

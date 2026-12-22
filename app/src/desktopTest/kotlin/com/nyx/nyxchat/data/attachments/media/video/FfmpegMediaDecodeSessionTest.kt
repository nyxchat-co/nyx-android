package com.nyx.nyxchat.data.attachments.media.video

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

/** [FfmpegMediaDecodeSession] against the system's `ffmpeg` on the small fixtures, without bwrap unless `NYX_TEST_BWRAP` says the run is in CI. */
class FfmpegMediaDecodeSessionTest {
    private val sessions = mutableListOf<FfmpegMediaDecodeSession>()

    @Before
    fun available() = SystemFfmpegSupport.assumeAvailable()

    @After
    fun close() = sessions.forEach { it.close() }

    private fun session(withAudio: Boolean = true) = FfmpegMediaDecodeSession(SystemFfmpegSupport.plain(), if (withAudio) SystemFfmpegSupport.audio() else null).also { sessions += it }

    private fun config(movie: Mp4Video, withAudio: Boolean) = movie.let {
        DecodeConfig(
            it.video.sps,
            it.video.pps,
            it.video.nalLengthSize,
            it.video.codedWidth,
            it.video.codedHeight,
            320,
            if (withAudio) it.audio?.let { audio -> AudioConfig(audio.config, audio.sampleRate, audio.channels) } else null,
        )
    }

    private fun describe(output: DecodeOutput?) = (output as? DecodeOutput.Failed)?.reason?.name ?: output.toString()

    private class Played(val frames: List<DecodeOutput.Frame>, val pcmBytes: Int, val outcome: DecodeOutput?)

    /** Submits every sample of [name] from the first, in decode order, drains and collects what comes back. */
    private fun play(name: String, withAudio: Boolean = true, from: Int = 0): Played {
        val bytes = VideoFixtures.bytes(name)
        val movie = Mp4VideoReader.read(RandomBytes.of(bytes))
        val decoder = session(withAudio)
        decoder.open(config(movie, withAudio))
        decoder.reset(1)
        val frames = mutableListOf<DecodeOutput.Frame>()
        var pcm = 0
        var last: DecodeOutput? = null
        val reader = Thread {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
            while (System.nanoTime() < deadline) {
                val output = decoder.poll(50) ?: continue
                when (output) {
                    is DecodeOutput.Frame -> synchronized(frames) { frames += output }
                    is DecodeOutput.Pcm -> pcm += output.samples.size
                    else -> {
                        last = output
                        return@Thread
                    }
                }
            }
        }.apply { start() }
        val video = movie.video.samples
        val source = RandomBytes.of(bytes)
        for (i in from until video.count) decoder.submitVideo(1, video.ptsUs[i], ByteArray(video.sizes[i]).also { source.read(video.offsets[i], it, 0, it.size) })
        movie.audio?.takeIf { withAudio }?.samples?.let { sound ->
            for (i in 0 until sound.count) decoder.submitAudio(1, sound.ptsUs[i], ByteArray(sound.sizes[i]).also { source.read(sound.offsets[i], it, 0, it.size) })
        }
        decoder.drain(1)
        reader.join(TimeUnit.SECONDS.toMillis(25))
        return Played(frames.toList(), pcm, last)
    }

    @Test
    fun `every sample comes back as a frame of the coded size with its own time, in order`() {
        val movie = VideoFixtures.movie("base.mp4")
        val played = play("base.mp4", withAudio = false)

        assertTrue("outcome ${describe(played.outcome)}", played.outcome is DecodeOutput.Drained)
        assertEquals(movie.video.samples.count, played.frames.size)
        assertEquals(movie.video.samples.ptsUs.sorted(), played.frames.map { it.ptsUs })
        assertTrue(played.frames.all { it.width == 320 && it.height == 240 && it.bgra.size == 320 * 240 * 4 && it.epoch == 1 })
        assertTrue("the first frame is black", played.frames.first().bgra.any { it.toInt() != 0 })
    }

    @Test
    fun `a stream with B-frames gets the times of its display order`() {
        val movie = VideoFixtures.movie("bframes.mp4")
        val played = play("bframes.mp4", withAudio = false)

        assertTrue("outcome ${describe(played.outcome)}", played.outcome is DecodeOutput.Drained)
        assertEquals(movie.video.samples.ptsUs.sorted(), played.frames.map { it.ptsUs })
    }

    @Test
    fun `the sound comes back as PCM of the track's rate and channels`() {
        val movie = VideoFixtures.movie("base.mp4")
        val audio = checkNotNull(movie.audio)
        val played = play("base.mp4")

        assertTrue("outcome ${describe(played.outcome)}", played.outcome is DecodeOutput.Drained)
        val seconds = played.pcmBytes / (audio.channels * 2.0) / audio.sampleRate
        assertTrue("$seconds s of sound", seconds in 1.8..2.3)
    }

    @Test
    fun `a reset starts again at an IDR picture of the new epoch`() {
        val bytes = VideoFixtures.bytes("base.mp4")
        val movie = Mp4VideoReader.read(RandomBytes.of(bytes))
        val decoder = session(withAudio = false)
        decoder.open(config(movie, false))
        val video = movie.video.samples
        val source = RandomBytes.of(bytes)
        fun unit(i: Int) = ByteArray(video.sizes[i]).also { source.read(video.offsets[i], it, 0, it.size) }
        decoder.reset(1)
        for (i in 0 until 5) decoder.submitVideo(1, video.ptsUs[i], unit(i))
        decoder.reset(2)
        decoder.submitVideo(1, video.ptsUs[0], unit(0))
        for (i in 0 until 3) decoder.submitVideo(2, video.ptsUs[i], unit(i))
        decoder.drain(2)

        val seen = mutableListOf<DecodeOutput>()
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
        while (System.nanoTime() < deadline && seen.none { it is DecodeOutput.Drained || it is DecodeOutput.Failed }) decoder.poll(50)?.let { seen += it }

        assertTrue(seen.last() is DecodeOutput.Drained)
        assertEquals(listOf(2, 2, 2), seen.filterIsInstance<DecodeOutput.Frame>().map { it.epoch })
    }

    @Test
    fun `a damaged unit fails the session instead of showing wrong times`() {
        val bytes = VideoFixtures.bytes("base.mp4")
        val movie = Mp4VideoReader.read(RandomBytes.of(bytes))
        val decoder = session(withAudio = false)
        decoder.open(config(movie, false))
        decoder.reset(1)

        val broken = ByteArray(40) { 7 }.also {
            it[0] = 0
            it[1] = 0
            it[2] = 0
            it[3] = 36
        }
        decoder.submitVideo(1, 0, broken)
        decoder.drain(1)

        var output: DecodeOutput? = null
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (System.nanoTime() < deadline && output !is DecodeOutput.Failed && output !is DecodeOutput.Drained) output = decoder.poll(50)
        assertTrue("outcome $output", output is DecodeOutput.Failed)
    }

    @Test
    fun `access units that are not whole NAL units are refused before ffmpeg sees them`() {
        val movie = VideoFixtures.movie("base.mp4")
        val decoder = session(withAudio = false)
        decoder.open(config(movie, false))
        decoder.reset(1)

        val failed = runCatching { decoder.submitVideo(1, 0, byteArrayOf(0, 0, 0, 9, 1)) }.exceptionOrNull()

        assertTrue(failed is java.io.IOException)
    }
}

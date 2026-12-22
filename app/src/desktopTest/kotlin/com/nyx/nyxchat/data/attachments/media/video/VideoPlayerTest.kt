package com.nyx.nyxchat.data.attachments.media.video

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.sound.sampled.SourceDataLine

/** [VideoPlayer] over a session that hands each access unit back as a frame at once, in decode order, and a clock the test moves. */
class VideoPlayerTest {

    private class FakeSession : MediaDecodeSession {
        val outputs = LinkedBlockingQueue<DecodeOutput>()
        val submitted = CopyOnWriteArrayList<Pair<Int, Long>>()
        val resets = CopyOnWriteArrayList<Int>()

        @Volatile var closed = false

        override fun open(config: DecodeConfig) = Unit

        override fun submitVideo(epoch: Int, ptsUs: Long, avcc: ByteArray) {
            submitted += epoch to ptsUs
            outputs.add(frame(epoch, ptsUs, (ptsUs / 1_000).toInt()))
        }

        override fun submitAudio(epoch: Int, ptsUs: Long, aac: ByteArray) {
            outputs.add(DecodeOutput.Pcm(epoch, ptsUs, ByteArray(PCM_BYTES)))
        }

        override fun reset(epoch: Int) {
            resets += epoch
            outputs.clear()
        }

        override fun drain(epoch: Int) {
            outputs.add(DecodeOutput.Drained(epoch))
        }

        override fun poll(timeoutMs: Long): DecodeOutput? = outputs.poll(timeoutMs, TimeUnit.MILLISECONDS)

        override fun close() {
            closed = true
        }
    }

    private val session = FakeSession()
    private val now = AtomicLong(0)
    private val shown = CopyOnWriteArrayList<Int>()
    private val ended = AtomicBoolean(false)
    private val failed = AtomicBoolean(false)
    private val players = mutableListOf<VideoPlayer>()

    @After
    fun closePlayers() = players.forEach { it.close() }

    private fun player(name: String): VideoPlayer {
        val source = RandomBytes.of(VideoFixtures.bytes(name))
        val movie = Mp4VideoReader.read(source).let { Mp4Video(it.video, null, it.durationMs) }
        val player = VideoPlayer(
            source = source,
            movie = movie,
            session = session,
            sink = { _, _, _, bgra -> shown += ByteBuffer.wrap(bgra).getInt() },
            onEnded = { ended.set(true) },
            onFailed = { failed.set(true) },
            nanoTime = now::get,
        )
        players += player
        return player.also { it.start() }
    }

    /** A sound line that has played what was written to it at once, and stands still after; [block] makes a write wait for the test. */
    private class FakeLine(private val block: CountDownLatch? = null) {
        val framePosition = AtomicLong(0)

        val line: SourceDataLine = Proxy.newProxyInstance(SourceDataLine::class.java.classLoader, arrayOf(SourceDataLine::class.java)) { _, method, args ->
            when (method.name) {
                "write" -> {
                    block?.await()
                    framePosition.addAndGet(((args[2] as Int) / PCM_FRAME_BYTES).toLong())
                    args[2]
                }
                "getLongFramePosition" -> framePosition.get()
                "drain", "start", "stop", "close", "flush", "open" -> null
                else -> error(method.name)
            }
        } as SourceDataLine
    }

    /** The first [audioFrames] sound frames of a movie, 24 ms of sound each at 44.1 kHz, so that the sound ends before the video does. */
    private fun playerWithSound(line: FakeLine, audioFrames: Int): VideoPlayer {
        val source = RandomBytes.of(VideoFixtures.bytes("base.mp4"))
        val base = Mp4VideoReader.read(source)
        val table = SampleTable(
            LongArray(audioFrames),
            IntArray(audioFrames) { 1 },
            LongArray(audioFrames) { it * AUDIO_FRAME_US },
            LongArray(audioFrames) { it * AUDIO_FRAME_US },
            null,
        )
        val sound = AacTrack(byteArrayOf(0x12, 0x10), 44_100, 1, table)
        val player = VideoPlayer(
            source = source,
            movie = Mp4Video(base.video, sound, base.durationMs),
            session = session,
            sink = { _, _, _, bgra -> shown += ByteBuffer.wrap(bgra).getInt() },
            onEnded = { ended.set(true) },
            onFailed = { failed.set(true) },
            openLine = { _, _ -> line.line },
            nanoTime = now::get,
        )
        players += player
        return player.also { it.start() }
    }

    private fun playing(player: VideoPlayer) {
        player.play()
        waitUntil("the clock to start") { player.isAdvancing }
    }

    private fun waitUntil(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!condition()) {
            check(System.nanoTime() < deadline) { "Timed out waiting for $what" }
            Thread.sleep(2)
        }
    }

    /** Moves the clock on one frame time at a time until [done], waiting after each step for the frame that is due to be shown. */
    private fun runUntil(what: String, done: () -> Boolean) {
        var steps = 0
        while (!done()) {
            check(++steps < 200) { "Timed out playing until $what" }
            val clockMs = now.addAndGet(if (steps == 1) FRAME_NS + FIRST_STEP_EXTRA_NS else FRAME_NS) / 1_000_000
            val due = minOf((clockMs - 1) / 40 * 40, 1_960).toInt()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (!done() && (shown.lastOrNull() ?: -1) < due && System.nanoTime() < deadline) Thread.sleep(2)
        }
    }

    private fun assertShowsEveryFrame(name: String) {
        val player = player(name)
        waitUntil("the first frame") { shown.isNotEmpty() }

        playing(player)
        runUntil("the end of $name") { ended.get() }

        assertEquals(name, List(50) { it * 40 }, shown.toList())
    }

    @Test
    fun `should show every frame once, in the order of their times`() = assertShowsEveryFrame("base.mp4")

    @Test
    fun `should show every frame once, in the order of their times, whatever order they were decoded in`() = assertShowsEveryFrame("bframes.mp4")

    @Test
    fun `should end a video without sound once its last frame is shown, at its length`() {
        val player = player("silent.mp4")

        playing(player)
        runUntil("the end") { ended.get() }

        assertEquals(2_000L, player.positionMs)
        assertFalse(failed.get())
    }

    @Test
    fun `should start a seek at the IDR picture before it and show no frame from before the target`() {
        val player = player("base.mp4")
        waitUntil("the first frame") { shown.isNotEmpty() }
        shown.clear()

        player.seekTo(1_500)
        waitUntil("the frame at the target") { shown.isNotEmpty() }

        assertEquals(1_000_000L, session.submitted.first { it.first == session.resets.last() }.second)
        assertTrue("${shown.toList()}", shown.first() in 1_500..1_560)
        assertEquals(1_500L, player.positionMs)
    }

    @Test
    fun `should drop what the session hands back for an epoch that has passed`() {
        val player = player("base.mp4")
        waitUntil("the first frame") { shown.isNotEmpty() }
        player.seekTo(500)
        waitUntil("the reset") { session.resets.size > 1 }
        val epoch = session.resets.last()

        session.outputs.add(frame(epoch - 1, 600_000L, STALE))
        session.outputs.add(DecodeOutput.Drained(epoch - 1))
        waitUntil("the frame at the target") { shown.any { it >= 500 } }
        Thread.sleep(50)

        assertFalse("${shown.toList()}", STALE in shown)
        assertFalse(ended.get())
    }

    @Test
    fun `should fail once and stop when the session fails`() {
        val player = player("base.mp4")
        waitUntil("the first frame") { shown.isNotEmpty() }
        player.play()

        session.outputs.add(DecodeOutput.Failed(DecodeFailure.DECODER))
        while (!failed.get()) now.addAndGet(FRAME_NS).also { Thread.sleep(5) }
        val before = shown.size
        player.play()
        now.addAndGet(500_000_000)
        Thread.sleep(50)

        assertEquals(before, shown.size)
    }

    @Test
    fun `should close the session and the source when it is closed`() {
        val player = player("base.mp4")

        player.close()

        assertTrue(session.closed)
    }

    @Test
    fun `should end a video whose sound ends before it does, by the system's time once the sound line stands still`() {
        val player = playerWithSound(FakeLine(), audioFrames = 10)
        waitUntil("the first frame") { shown.isNotEmpty() }

        playing(player)
        var steps = 0
        while (!ended.get()) {
            check(++steps < 400) { "Timed out waiting for the end" }
            now.addAndGet(FRAME_NS)
            Thread.sleep(5)
        }

        assertFalse(failed.get())
        assertFalse(player.isAdvancing)
    }

    @Test
    fun `should not count a player whose position stands still as playing`() {
        val held = CountDownLatch(1)
        val player = playerWithSound(FakeLine(held), audioFrames = 40)
        waitUntil("the first frame") { shown.isNotEmpty() }

        playing(player)
        waitUntil("sound waiting on the line") { session.submitted.size > 3 }
        now.addAndGet(4_000_000_000L)
        waitUntil("a position that has stood still") { !player.isAdvancing }
        held.countDown()

        assertFalse(ended.get())
        assertFalse(failed.get())
    }

    private companion object {
        const val PCM_BYTES = 1_024
        const val PCM_FRAME_BYTES = 2
        const val AUDIO_FRAME_US = 23_220L
        const val STALE = 9_999
        const val FRAME_NS = 40_000_000L

        /** A millisecond, so that a frame a hundred microseconds past its frame time is due too. */
        const val FIRST_STEP_EXTRA_NS = 1_000_000L

        fun frame(epoch: Int, ptsUs: Long, marker: Int) = DecodeOutput.Frame(epoch, ptsUs, 1, 1, ByteBuffer.allocate(4).putInt(marker).array())
    }
}

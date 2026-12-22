package com.nyx.nyxchat.data.attachments.media.video

import com.nyx.nyxchat.utils.logging.Logger
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.SourceDataLine

/** Where a [VideoPlayer] draws: the frame as the decoder made it, [rotation] degrees still to turn it clockwise. */
fun interface FrameSink {
    fun show(width: Int, height: Int, rotation: Int, bgra: ByteArray)
}

/**
 * Plays an H.264 video from [source] (`docs/protocols/attachments.md`): the access units go to [session] in decode order, at most
 * [AHEAD_US] ahead of the clock, and the frames and the sound come back from it. This class is the clock: the sound line's
 * frame position while there is sound, the system's nanosecond time otherwise and once the sound has played out. Frames wait in a
 * list sorted by presentation time, and the latest one that is due is drawn on [sink]; a frame that is already late when a later
 * one is due is skipped. No more than [MAX_IN_FLIGHT] pictures are out at a time, from the feeder's submit to the frame leaving the list,
 * so a write to the session never waits on the player, which always collects what the session has. A seek moves the epoch on and
 * restarts from the last IDR picture at or before it, and the frames before the target are dropped; so is whatever the session still
 * hands back of an earlier epoch. Muting writes silence, so the sound line keeps the clock. When no sound line opens, or the line stops
 * taking sound for [UNDERRUN_NS], the system's time takes over, and a video that has played [END_SLACK_US] past its length ends.
 *
 * [play], [pause] and [seekTo] return at once: they run on the player's own thread, where a sound line or a pipe may make them wait.
 *
 * [onEnded] runs on the render thread when everything has played, [onFailed] when the source, the session or the decoder fails; both
 * leave the player stopped. Nothing is written to disk.
 */
class VideoPlayer(
    private val source: RandomBytes,
    private val movie: Mp4Video,
    private val session: MediaDecodeSession,
    private val sink: FrameSink,
    private val onEnded: () -> Unit,
    private val onFailed: () -> Unit,
    private val openLine: (sampleRate: Int, channels: Int) -> SourceDataLine = ::defaultLine,
    private val nanoTime: () -> Long = System::nanoTime,
) : Closeable {
    private val video = movie.video
    private val audio = movie.audio
    private val durationUs = movie.durationMs * MICROS_PER_MILLI
    private val lock = Any()
    private val soundQueue = LinkedBlockingQueue<Any>()
    private val frames = ArrayList<DecodeOutput.Frame>()
    private val control = Executors.newSingleThreadExecutor { Thread(it, "video-control").apply { isDaemon = true } }

    @Volatile private var epoch = 0

    @Volatile private var closed = false

    @Volatile private var playing = false

    @Volatile private var targetUs = 0L

    @Volatile private var pausedUs = 0L

    @Volatile private var anchorUs = 0L

    @Volatile private var anchorNs = 0L

    @Volatile private var line: SourceDataLine? = null

    @Volatile private var soundLive = false

    @Volatile private var soundBaseUs = 0L

    @Volatile private var drained = false

    @Volatile private var ended = false

    @Volatile private var failed = false

    @Volatile private var inFlight = AtomicInteger()

    @Volatile private var audioSubmitted = AtomicInteger()

    @Volatile private var pcmBytes = 0L

    @Volatile private var lastClockUs = 0L

    @Volatile private var progressNs = 0L

    @Volatile var muted = false

    private var lastShownUs = Long.MIN_VALUE
    private var shownSinceSeek = false

    /** How far the video has played, in milliseconds. */
    val positionMs: Long get() = (clockUs().coerceIn(0, durationUs)) / MICROS_PER_MILLI

    val durationMs: Long get() = movie.durationMs

    /** Whether it is playing and the picture moves: not failed, not ended, and the position has moved within [ADVANCING_NS]. */
    val isAdvancing: Boolean get() = playing && !failed && !ended && !closed && nanoTime() - progressNs <= ADVANCING_NS

    /** Opens the decoder and gets the first frames ready at the start; paused. Throws [IOException] when the decoder does not open. */
    fun start() {
        session.open(
            DecodeConfig(
                video.sps,
                video.pps,
                video.nalLengthSize,
                video.codedWidth,
                video.codedHeight,
                maxOf(video.codedWidth, video.codedHeight),
                audio?.let { AudioConfig(it.config, it.sampleRate, it.channels) },
            ),
        )
        Thread(::render, "video-render").apply { isDaemon = true }.start()
        Thread(::sound, "video-sound").apply { isDaemon = true }.start()
        control.submit { moveTo(0) }.get()
    }

    /** Plays from where it stands; from the beginning when it has played to the end. */
    fun play() = post {
        if (ended) moveTo(0)
        startPlaying()
    }

    fun pause() = post {
        synchronized(lock) {
            if (!playing) return@post
            pausedUs = clockUs()
            playing = false
            line?.stop()
        }
    }

    /** Moves to [positionMs] and goes on playing if it was playing. */
    fun seekTo(positionMs: Long) = post { moveTo(positionMs) }

    private fun post(task: () -> Unit) {
        try {
            control.execute {
                try {
                    task()
                } catch (e: Exception) {
                    fail("control")
                }
            }
        } catch (e: RejectedExecutionException) {
            // Closed
        }
    }

    private fun startPlaying() {
        synchronized(lock) {
            if (closed || playing || failed) return
            anchorUs = pausedUs
            anchorNs = nanoTime()
            progressNs = anchorNs
            playing = true
            line?.start()
        }
    }

    private fun moveTo(positionMs: Long) {
        var wasPlaying = false
        var next = 0
        var target = 0L
        synchronized(lock) {
            if (closed) return
            wasPlaying = playing
            playing = false
            target = (positionMs * MICROS_PER_MILLI).coerceIn(0, maxOf(0, durationUs - 1))
            next = epoch + 1
            epoch = next
            targetUs = target
            pausedUs = target
            anchorUs = target
            soundBaseUs = target
            frames.clear()
            soundQueue.clear()
            drained = false
            ended = false
            lastShownUs = Long.MIN_VALUE
            shownSinceSeek = false
            inFlight = AtomicInteger()
            audioSubmitted = AtomicInteger()
            pcmBytes = 0
            line?.close()
            line = audio?.let {
                try {
                    openLine(it.sampleRate, it.channels)
                } catch (e: Exception) {
                    null
                }
            }
            soundLive = line != null
        }
        try {
            session.reset(next)
        } catch (e: IOException) {
            fail("reset")
            return
        }
        Thread({ feed(next, target) }, "video-feed").apply { isDaemon = true }.start()
        if (wasPlaying) startPlaying()
    }

    /** Submits the samples from the IDR picture at or before [fromUs], video and sound in the order they are decoded, until [myEpoch] passes. */
    private fun feed(myEpoch: Int, fromUs: Long) {
        val credits = inFlight
        val soundSubmitted = audioSubmitted
        try {
            val video = video.samples
            var videoIndex = this.video.idrAtOrBefore(source, fromUs) { epoch == myEpoch && !closed }
            val sound = audio?.samples
            var soundIndex = sound?.let { firstAudioFrame(it, fromUs) } ?: 0
            while (epoch == myEpoch && !closed) {
                val videoTime = if (videoIndex < video.count) video.dtsUs[videoIndex] else NONE
                val soundTime = if (sound != null && soundIndex < sound.count) sound.ptsUs[soundIndex] else NONE
                val next = minOf(videoTime, soundTime)
                if (next == NONE) {
                    session.drain(myEpoch)
                    return
                }
                val takesVideo = sound == null || videoTime <= soundTime
                if (next > clockUs() + AHEAD_US || takesVideo && credits.get() >= MAX_IN_FLIGHT) {
                    Thread.sleep(FEED_WAIT_MS)
                    continue
                }
                if (takesVideo) {
                    credits.incrementAndGet()
                    session.submitVideo(myEpoch, video.ptsUs[videoIndex], read(video.offsets[videoIndex], video.sizes[videoIndex]))
                    videoIndex++
                } else {
                    soundSubmitted.incrementAndGet()
                    session.submitAudio(myEpoch, sound.ptsUs[soundIndex], read(sound.offsets[soundIndex], sound.sizes[soundIndex]))
                    soundIndex++
                }
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (e: Throwable) {
            if (epoch == myEpoch && !closed) fail("feed")
        }
    }

    /** The sound frame to start from for [fromUs]: the one before the first that is shown at or after it, which the decoder primes on. */
    private fun firstAudioFrame(sound: SampleTable, fromUs: Long): Int {
        var index = 0
        while (index < sound.count && sound.ptsUs[index] < fromUs) index++
        return maxOf(0, index - 1)
    }

    private fun read(offset: Long, size: Int): ByteArray = ByteArray(size).also { source.read(offset, it, 0, size) }

    private fun render() {
        try {
            while (!closed) {
                session.poll(TICK_MS)?.let(::handle)
                present()
                watchClock()
                finishIfPlayedOut()
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    private fun handle(output: DecodeOutput) {
        synchronized(lock) {
            when (output) {
                is DecodeOutput.Frame -> if (output.epoch == epoch) {
                    if (output.ptsUs >= targetUs) insert(output) else inFlight.decrementAndGet()
                }
                is DecodeOutput.Pcm -> if (output.epoch == epoch) {
                    pcmBytes += output.samples.size
                    val allowed = (audioSubmitted.get() + PCM_SLACK_UNITS).toLong() * MAX_PCM_BYTES_PER_UNIT
                    if (pcmBytes > allowed) fail("sound") else soundQueue.add(output)
                }
                is DecodeOutput.Drained -> if (output.epoch == epoch) {
                    drained = true
                    soundQueue.add(SoundEnd(output.epoch))
                }
                is DecodeOutput.Failed -> fail(output.reason.name)
                DecodeOutput.Ready -> Unit
            }
        }
    }

    private fun insert(frame: DecodeOutput.Frame) {
        var at = frames.size
        while (at > 0 && frames[at - 1].ptsUs > frame.ptsUs) at--
        frames.add(at, frame)
    }

    private fun present() {
        var showEpoch = 0
        val shown = synchronized(lock) {
            showEpoch = epoch
            val due = if (playing) {
                val clock = clockUs()
                var latest: DecodeOutput.Frame? = null
                while (frames.isNotEmpty() && frames[0].ptsUs <= clock) {
                    val frame = frames.removeAt(0)
                    inFlight.decrementAndGet()
                    if (frame.ptsUs >= lastShownUs) latest = frame
                }
                latest
            } else if (!shownSinceSeek && (frames.size >= FIRST_FRAME_DEPTH || (drained && frames.isNotEmpty()))) {
                inFlight.decrementAndGet()
                frames.removeAt(0)
            } else {
                null
            }
            if (due != null) {
                lastShownUs = due.ptsUs
                shownSinceSeek = true
            }
            due
        } ?: return
        if (epoch == showEpoch) sink.show(shown.width, shown.height, video.rotation, shown.bgra)
    }

    /** Notes when the position last moved, and hands the clock to the system's time once a sound line that has nothing to play has stood still. */
    private fun watchClock() {
        val output = line
        val standingStill = synchronized(lock) {
            val clock = clockUs()
            if (clock != lastClockUs || !playing) {
                lastClockUs = clock
                progressNs = nanoTime()
            }
            playing && soundLive && soundQueue.isEmpty() && nanoTime() - progressNs > UNDERRUN_NS
        }
        if (standingStill && output != null) handOverClock(output)
    }

    private fun finishIfPlayedOut() {
        val finished = synchronized(lock) {
            val played = playing && (drained && frames.isEmpty() && !soundLive || clockUs() >= durationUs + END_SLACK_US)
            if (played) {
                playing = false
                ended = true
                pausedUs = durationUs
                line?.stop()
            }
            played
        }
        if (finished) onEnded()
    }

    /** The sound line writes what the decoder made of the sound, zeros while muted, and tells the clock once it has played out. */
    private fun sound() {
        try {
            while (!closed) {
                val item = soundQueue.poll(TICK_MS, TimeUnit.MILLISECONDS) ?: continue
                val output = line ?: continue
                try {
                    when (item) {
                        is DecodeOutput.Pcm -> if (item.epoch == epoch) write(output, item)
                        is SoundEnd -> if (item.epoch == epoch) {
                            output.drain()
                            handOverClock(output)
                        }
                    }
                } catch (e: RuntimeException) {
                    // The line was closed under a write by a seek or a close
                }
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    private fun write(output: SourceDataLine, pcm: DecodeOutput.Pcm) {
        val sound = checkNotNull(audio)
        val frameBytes = sound.channels * Short.SIZE_BYTES
        val skip = ((targetUs - pcm.ptsUs).coerceAtLeast(0) * sound.sampleRate / MICROS_PER_SECOND).toInt() * frameBytes
        if (skip >= pcm.samples.size) return
        val bytes = if (muted) ByteArray(pcm.samples.size - skip) else pcm.samples.copyOfRange(skip, pcm.samples.size)
        output.write(bytes, 0, bytes.size)
    }

    /** The sound has all been played: the clock goes on from where the line's stopped, by the system's time. */
    private fun handOverClock(output: SourceDataLine) {
        synchronized(lock) {
            if (!soundLive) return
            val at = soundClockUs(output)
            anchorUs = at
            anchorNs = nanoTime()
            soundLive = false
        }
    }

    private fun clockUs(): Long {
        if (!playing) return pausedUs
        val output = line
        return if (soundLive && output != null) soundClockUs(output) else anchorUs + (nanoTime() - anchorNs) / NANOS_PER_MICRO
    }

    private fun soundClockUs(output: SourceDataLine): Long = soundBaseUs + output.longFramePosition * MICROS_PER_SECOND / checkNotNull(audio).sampleRate

    private fun fail(reason: String) {
        val first = synchronized(lock) {
            val already = failed
            failed = true
            playing = false
            !already
        }
        if (!first || closed) return
        Logger.w(TAG, "Video playback failed: $reason")
        onFailed()
    }

    override fun close() {
        synchronized(lock) {
            closed = true
            playing = false
            line?.close()
            line = null
            frames.clear()
        }
        control.shutdownNow()
        session.close()
        source.close()
    }

    private class SoundEnd(val epoch: Int)

    companion object {
        /** How far ahead of the clock access units are submitted. */
        const val AHEAD_US = 500_000L

        /** Pictures out at a time: submitted and not yet shown or dropped. */
        const val MAX_IN_FLIGHT = 12

        /** How long the position may stand still while it plays before it no longer counts as advancing. */
        const val ADVANCING_NS = 3_000_000_000L

        /** How long a sound line may stand still, with nothing queued for it, before the system's time takes the clock. */
        const val UNDERRUN_NS = 2_000_000_000L

        /** How far past its length a video plays before it is ended. */
        const val END_SLACK_US = 1_000_000L

        private const val TAG = "VideoPlayer"
        private const val NONE = Long.MAX_VALUE
        private const val TICK_MS = 5L
        private const val FEED_WAIT_MS = 5L
        private const val FIRST_FRAME_DEPTH = 3
        private const val PCM_SLACK_UNITS = 4
        private const val MAX_PCM_BYTES_PER_UNIT = 2048 * 2 * Short.SIZE_BYTES
        private const val MICROS_PER_MILLI = 1_000L
        private const val MICROS_PER_SECOND = 1_000_000L
        private const val NANOS_PER_MICRO = 1_000L

        private fun defaultLine(sampleRate: Int, channels: Int): SourceDataLine {
            val format = AudioFormat(sampleRate.toFloat(), Short.SIZE_BITS, channels, true, false)
            return AudioSystem.getSourceDataLine(format).also { it.open(format, sampleRate * channels * Short.SIZE_BYTES / 2) }
        }
    }
}

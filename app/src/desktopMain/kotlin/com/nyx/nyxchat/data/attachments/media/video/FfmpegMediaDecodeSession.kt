package com.nyx.nyxchat.data.attachments.media.video

import com.nyx.nyxchat.data.attachments.media.AdtsFraming
import com.nyx.nyxchat.utils.logging.Logger
import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * [MediaDecodeSession] on Linux: the video goes as an H.264 byte stream into the system's `ffmpeg` ([SystemFfmpeg]) and comes back as raw
 * BGRA frames, and the sound goes as ADTS into the bundled FFmpeg ([audioDecoder]) and comes back as 16-bit PCM, so that sound needs no
 * system codec. Both run in the isolation of [SystemFfmpeg] and talk on their pipes only.
 *
 * `ffmpeg` hands frames back in display order and without a time, so the k-th frame of a run of access units that starts at an IDR
 * picture is given the k-th smallest time of what was submitted since that picture. A run that ends with a different number of
 * frames than it was given access units, as a damaged stream can, fails the session instead of showing wrong times. [reset] kills both
 * processes and starts them again; a [drain] closes their input and ends them, so only a [reset] goes on after it.
 *
 * A write that stalls for [STALL_MS], a process that exits early, or a frame cut short fails the session: [poll] answers
 * [DecodeOutput.Failed]. Only the name of a failure is ever logged.
 */
class FfmpegMediaDecodeSession(
    private val ffmpeg: SystemFfmpeg,
    private val audioDecoder: ((arguments: List<String>) -> Process)?,
) : MediaDecodeSession {
    private val outputs = LinkedBlockingQueue<DecodeOutput>(QUEUE_CAPACITY)
    private val writeLock = Any()
    private var config: DecodeConfig? = null
    private var width = 0
    private var height = 0
    private val version by lazy { ffmpeg.version() }

    @Volatile private var run: Run? = null

    @Volatile private var epoch = 0

    @Volatile private var closed = false

    @Volatile private var failure: DecodeFailure? = null

    @Volatile private var writingSince = 0L

    /** The two processes of one start, and what is known of the access units they were given. */
    private inner class Run(val epoch: Int, val video: Process, val audio: Process?) {
        /** The submitted times since each IDR picture, kept sorted; a group that is closed has all its units. */
        val groups = ArrayDeque<Group>()
        var fed = 0
        var emitted = 0
        var parametersSent = false
        var audioBaseUs = -1L
        var audioFrames = 0L
        var draining = false
        var videoEnded = false
        var audioEnded = audio == null

        /** Set once the processes are killed, by a reset, a close or a failure: what they still say is nobody's. */
        @Volatile var stopped = false

        fun kill() {
            stopped = true
            video.destroyForcibly()
            audio?.destroyForcibly()
        }
    }

    private class Group {
        val times = ArrayList<Long>()
        var emitted = 0
        var closed = false

        fun add(ptsUs: Long) {
            var at = times.size
            while (at > 0 && times[at - 1] > ptsUs) at--
            times.add(at, ptsUs)
        }
    }

    override fun open(config: DecodeConfig) {
        if (!ffmpeg.present) throw IOException("The system has no FFmpeg")
        if (config.audio != null && audioDecoder == null) throw IOException("There is no decoder for the sound")
        this.config = config
        val longEdge = maxOf(config.codedWidth, config.codedHeight)
        val scale = if (longEdge > config.maxEdge) config.maxEdge.toDouble() / longEdge else 1.0
        width = maxOf(2, (config.codedWidth * scale).toInt() and 1.inv())
        height = maxOf(2, (config.codedHeight * scale).toInt() and 1.inv())
        Thread({ watch() }, "ffmpeg-decode-watchdog").apply { isDaemon = true }.start()
        try {
            synchronized(writeLock) { run = start(epoch) }
        } catch (e: IOException) {
            close()
            throw e
        }
    }

    private fun start(forEpoch: Int): Run {
        val video = ffmpeg.ffmpeg(FfmpegCommands.decodeVideo(width, height, version))
        val audio = try {
            config?.audio?.let { audioDecoder?.invoke(FfmpegCommands.decodeSound(it.channels, it.sampleRate)) }
        } catch (e: IOException) {
            video.destroyForcibly()
            throw e
        }
        val started = Run(forEpoch, video, audio)
        Thread({ readFrames(started) }, "ffmpeg-video-reader").apply { isDaemon = true }.start()
        if (audio != null) Thread({ readSound(started, checkNotNull(config?.audio)) }, "ffmpeg-sound-reader").apply { isDaemon = true }.start()
        return started
    }

    override fun submitVideo(epoch: Int, ptsUs: Long, avcc: ByteArray) {
        val config = checkNotNull(config)
        val unit = AnnexB.fromAvcc(avcc, config.nalLengthSize)
        val idr = AnnexB.startsWithIdr(avcc, config.nalLengthSize)
        synchronized(writeLock) {
            val current = run ?: throw IOException("The decoder is not open")
            if (epoch != this.epoch || current.epoch != epoch) return
            synchronized(current) {
                if (current.groups.isEmpty() || idr) {
                    current.groups.lastOrNull()?.closed = true
                    current.groups.addLast(Group())
                }
                current.groups.last().add(ptsUs)
                current.fed++
            }
            val head = if (current.parametersSent) ByteArray(0) else AnnexB.parameterSets(config)
            current.parametersSent = true
            write(current, current.video, head + unit + AnnexB.DELIMITER)
        }
    }

    override fun submitAudio(epoch: Int, ptsUs: Long, aac: ByteArray) {
        val audio = checkNotNull(config?.audio)
        val framed = try {
            AdtsFraming.frame(audio.config, aac)
        } catch (e: IllegalArgumentException) {
            throw IOException("A sound frame that ADTS cannot carry")
        }
        synchronized(writeLock) {
            val current = run ?: throw IOException("The decoder is not open")
            if (epoch != this.epoch || current.epoch != epoch) return
            val process = current.audio ?: throw IOException("There is no decoder for the sound")
            synchronized(current) { if (current.audioBaseUs < 0) current.audioBaseUs = ptsUs }
            write(current, process, framed)
        }
    }

    override fun reset(epoch: Int) {
        this.epoch = epoch
        val old = run
        run = null
        old?.kill()
        outputs.clear()
        if (closed) return
        synchronized(writeLock) { if (!closed) run = start(epoch) }
    }

    override fun drain(epoch: Int) {
        synchronized(writeLock) {
            val current = run ?: throw IOException("The decoder is not open")
            if (epoch != this.epoch || current.epoch != epoch) return
            synchronized(current) { current.draining = true }
            try {
                current.video.outputStream.close()
                current.audio?.outputStream?.close()
            } catch (e: IOException) {
                // A process that is gone has nothing to be told; its reader says so
            }
            finishIfDone(current)
        }
    }

    override fun poll(timeoutMs: Long): DecodeOutput? {
        outputs.poll(timeoutMs, TimeUnit.MILLISECONDS)?.let { return it }
        return failure?.let { DecodeOutput.Failed(it) }
    }

    override fun close() {
        closed = true
        run?.kill()
        run = null
        outputs.clear()
    }

    /** One write to [process], which a stall or a dead process turns into a failure of the session and an [IOException] here. */
    private fun write(current: Run, process: Process, bytes: ByteArray) {
        writingSince = System.nanoTime()
        try {
            process.outputStream.write(bytes)
            process.outputStream.flush()
        } catch (e: IOException) {
            if (!current.stopped && !closed) {
                fail(current, DecodeFailure.CHILD_EXITED)
                throw e
            }
        } finally {
            writingSince = 0
        }
    }

    private fun readFrames(current: Run) {
        val frameBytes = width * height * BYTES_PER_PIXEL
        try {
            val input = current.video.inputStream
            while (!current.stopped) {
                val frame = ByteArray(frameBytes)
                val count = input.readNBytes(frame, 0, frameBytes)
                if (count == 0) break
                if (count < frameBytes) return fail(current, DecodeFailure.DECODER)
                val ptsUs = nextTime(current) ?: return fail(current, DecodeFailure.DECODER)
                emit(current, DecodeOutput.Frame(current.epoch, ptsUs, width, height, frame))
            }
        } catch (e: IOException) {
            return fail(current, DecodeFailure.CHILD_EXITED)
        }
        synchronized(current) { current.videoEnded = true }
        finishIfDone(current)
    }

    /** The time of the next frame: the one the group at the front of the queue still owes, which has the smallest. */
    private fun nextTime(current: Run): Long? = synchronized(current) {
        val groups = current.groups
        while (groups.isNotEmpty() && groups.first().closed && groups.first().emitted == groups.first().times.size) groups.removeFirst()
        val front = groups.firstOrNull() ?: return null
        if (front.emitted == front.times.size) return null
        current.emitted++
        front.times[front.emitted++]
    }

    private fun readSound(current: Run, audio: AudioConfig) {
        val frameBytes = audio.channels * Short.SIZE_BYTES
        val chunk = ByteArray(SOUND_CHUNK_BYTES / frameBytes * frameBytes)
        try {
            val input = checkNotNull(current.audio).inputStream
            while (!current.stopped) {
                val count = input.readNBytes(chunk, 0, chunk.size)
                if (count == 0) break
                val whole = count / frameBytes * frameBytes
                val ptsUs = synchronized(current) {
                    (if (current.audioBaseUs < 0) 0 else current.audioBaseUs) + current.audioFrames * MICROS_PER_SECOND / audio.sampleRate
                }
                synchronized(current) { current.audioFrames += whole / frameBytes }
                emit(current, DecodeOutput.Pcm(current.epoch, ptsUs, chunk.copyOf(whole)))
                if (count < chunk.size) break
            }
        } catch (e: IOException) {
            return fail(current, DecodeFailure.CHILD_EXITED)
        }
        synchronized(current) { current.audioEnded = true }
        finishIfDone(current)
    }

    /** Ends a drained run once both processes have said everything: with the count of frames that was submitted, or with a failure. */
    private fun finishIfDone(current: Run) {
        val result = synchronized(current) {
            if (!current.draining || !current.videoEnded || !current.audioEnded) return
            if (current.emitted == current.fed) DecodeOutput.Drained(current.epoch) else DecodeOutput.Failed(DecodeFailure.DECODER)
        }
        if (result is DecodeOutput.Failed) fail(current, result.reason) else emit(current, result)
    }

    private fun emit(current: Run, output: DecodeOutput) {
        while (!current.stopped && !closed) if (outputs.offer(output, WAIT_MS, TimeUnit.MILLISECONDS)) return
    }

    private fun fail(current: Run, reason: DecodeFailure) {
        if (closed || current.stopped) return
        Logger.w(TAG, "Video decoder failed: ${reason.name}")
        failure = failure ?: reason
        current.kill()
    }

    /** Kills the processes when a write to them has not finished for [STALL_MS]. */
    private fun watch() {
        while (!closed) {
            Thread.sleep(WATCH_MS)
            val since = writingSince
            val current = run
            if (since != 0L && current != null && outputs.remainingCapacity() > 0 && System.nanoTime() - since > STALL_MS * NANOS_PER_MILLI) fail(current, DecodeFailure.TIMEOUT)
        }
    }

    private companion object {
        const val TAG = "FfmpegDecode"
        const val QUEUE_CAPACITY = 4
        const val BYTES_PER_PIXEL = 4
        const val SOUND_CHUNK_BYTES = 4_096
        const val STALL_MS = 10_000L
        const val WAIT_MS = 20L
        const val WATCH_MS = 100L
        const val NANOS_PER_MILLI = 1_000_000L
        const val MICROS_PER_SECOND = 1_000_000L
    }
}

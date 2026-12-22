package com.nyx.nyxchat.data.attachments.media.video

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * [MediaDecodeSession] that keeps the system's H.264 and AAC decoders out of this process: one long-lived child from [start], in
 * the sandbox of the image decoder, takes the access units over its standard input and answers with frames and sound on its
 * standard output ([VideoDecodeWire]). A thread of this class always drains the child's output, so a child never waits on the
 * player; what the player has not collected is held at most [QUEUE_CAPACITY] outputs deep, then the thread waits, and the
 * child with it, until the player polls. [reset] throws away what is held, and an output of an earlier epoch is never held.
 *
 * A child that dies, that answers with something the wire does not allow, or that does not take what it is sent for [stallMs] while
 * it says nothing, is killed and the session fails: [poll] answers [DecodeOutput.Failed]. A write that waits because the player has not
 * collected what the child made is not the child's silence, and does not count. Nothing here writes a file or logs anything but the
 * name of the failure.
 */
class ChildMediaDecodeSession(
    private val start: () -> Process,
    private val stallMs: Long = STALL_MS,
) : MediaDecodeSession {
    private val outputs = LinkedBlockingQueue<DecodeOutput>()
    private val writeLock = Any()
    private var child: Process? = null
    private var sink: BufferedOutputStream? = null

    @Volatile private var epoch = 0

    @Volatile private var closed = false

    @Volatile private var failure: DecodeFailure? = null

    @Volatile private var writingSince = 0L

    @Volatile private var heardAt = Long.MIN_VALUE

    @Volatile private var heldBackAt = Long.MIN_VALUE

    override fun open(config: DecodeConfig) {
        val process = start()
        child = process
        sink = BufferedOutputStream(process.outputStream)
        Thread({ readOutputs(process) }, "video-decode-reader").apply { isDaemon = true }.start()
        Thread({ watch(process) }, "video-decode-watchdog").apply { isDaemon = true }.start()
        write(DecodeCommand.Open(config))
        val deadline = System.nanoTime() + stallMs * NANOS_PER_MILLI
        var first: DecodeOutput? = null
        while (first == null && failure == null && System.nanoTime() < deadline) first = outputs.poll(WAIT_MS, TimeUnit.MILLISECONDS)
        if (first != DecodeOutput.Ready) {
            close()
            throw IOException("The video decoder did not start")
        }
    }

    override fun submitVideo(epoch: Int, ptsUs: Long, avcc: ByteArray) = write(DecodeCommand.Video(epoch, ptsUs, avcc))

    override fun submitAudio(epoch: Int, ptsUs: Long, aac: ByteArray) = write(DecodeCommand.Audio(epoch, ptsUs, aac))

    override fun reset(epoch: Int) {
        this.epoch = epoch
        outputs.removeIf { it is DecodeOutput.Frame || it is DecodeOutput.Pcm || it is DecodeOutput.Drained }
        write(DecodeCommand.Reset(epoch))
    }

    override fun drain(epoch: Int) = write(DecodeCommand.Drain(epoch))

    override fun poll(timeoutMs: Long): DecodeOutput? {
        outputs.poll(timeoutMs, TimeUnit.MILLISECONDS)?.let { return it }
        return failure?.let { DecodeOutput.Failed(it) }
    }

    override fun close() {
        closed = true
        child?.destroyForcibly()
        outputs.clear()
    }

    /** One command to the child; a write that fails or stalls fails the session, and the caller's own call with it. */
    private fun write(command: DecodeCommand) {
        val out = sink ?: throw IOException("The video decoder is not open")
        synchronized(writeLock) {
            writingSince = System.nanoTime()
            try {
                VideoDecodeWire.writeCommand(out, command)
            } catch (e: IOException) {
                fail(DecodeFailure.CHILD_EXITED)
                throw e
            } finally {
                writingSince = 0
            }
        }
    }

    private fun readOutputs(process: Process) {
        val input = BufferedInputStream(process.inputStream)
        try {
            while (!closed) {
                val output = VideoDecodeWire.readOutput(input) ?: break
                heardAt = System.nanoTime()
                if (output is DecodeOutput.Failed) {
                    fail(output.reason)
                    return
                }
                if (!held(output)) continue
                outputs.put(output)
                while (outputs.size > QUEUE_CAPACITY && !closed) {
                    heldBackAt = System.nanoTime()
                    Thread.sleep(WAIT_MS)
                }
            }
            if (!closed) fail(DecodeFailure.CHILD_EXITED)
        } catch (e: IOException) {
            if (!closed) fail(DecodeFailure.PROTOCOL)
        }
    }

    /** Whether [output] belongs to the epoch the player is in: anything of an earlier one is dropped here. */
    private fun held(output: DecodeOutput): Boolean = when (output) {
        is DecodeOutput.Frame -> output.epoch == epoch
        is DecodeOutput.Pcm -> output.epoch == epoch
        is DecodeOutput.Drained -> output.epoch == epoch
        else -> true
    }

    /** Kills the child when a write to it has not finished for [stallMs] and the child has said nothing in that time, nor been held back by the player. */
    private fun watch(process: Process) {
        while (!closed && process.isAlive) {
            Thread.sleep(WAIT_MS)
            val since = writingSince
            if (since != 0L && System.nanoTime() - maxOf(since, heardAt, heldBackAt) > stallMs * NANOS_PER_MILLI) {
                fail(DecodeFailure.TIMEOUT)
                return
            }
        }
    }

    private fun fail(reason: DecodeFailure) {
        if (closed) return
        failure = failure ?: reason
        child?.destroyForcibly()
    }

    private companion object {
        /** A child that has not taken a write, while saying nothing, or answered the open, in this long is stuck. */
        const val STALL_MS = 10_000L
        const val QUEUE_CAPACITY = 4
        const val WAIT_MS = 10L
        const val NANOS_PER_MILLI = 1_000_000L
    }
}

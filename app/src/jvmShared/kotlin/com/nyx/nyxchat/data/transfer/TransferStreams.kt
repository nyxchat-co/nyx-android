package com.nyx.nyxchat.data.transfer

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** What the transfer hands the archive layer: the 32 byte session key and the stream. The holder zeroes [sessionKey]. */
class TransferChannel<S>(val sessionKey: ByteArray, val stream: S) {
    override fun toString() = "TransferChannel"
}

/**
 * Counts bytes and reports progress at most every [STEP] bytes. Closing flushes and runs
 * [closeAction] (the server half-closes its output), never closing the socket: the completion
 * acknowledgement still has to cross it.
 */
internal class TrackedOutputStream(
    private val delegate: OutputStream,
    private val closeAction: () -> Unit,
    private val onBytes: (Long) -> Unit,
    private val onClosed: () -> Unit,
    private val onError: (IOException) -> Unit,
) : OutputStream() {
    private var total = 0L
    private var reported = 0L
    private var closed = false

    override fun write(b: Int) = guard { delegate.write(b) }.also { advance(1) }

    override fun write(b: ByteArray, off: Int, len: Int) = guard { delegate.write(b, off, len) }.also { advance(len) }

    override fun flush() = guard { delegate.flush() }

    override fun close() {
        if (closed) return
        closed = true
        try {
            delegate.flush()
        } catch (e: IOException) {
            onError(e)
            throw e
        }
        closeAction()
        onBytes(total)
        onClosed()
    }

    private fun advance(n: Int) {
        total += n
        if (total - reported >= STEP) {
            reported = total
            onBytes(total)
        }
    }

    private inline fun guard(block: () -> Unit) {
        try {
            block()
        } catch (e: IOException) {
            onError(e)
            throw e
        }
    }
}

internal class TrackedInputStream(
    private val delegate: InputStream,
    private val onBytes: (Long) -> Unit,
    private val onFirstBytes: () -> Unit,
    private val onEnd: () -> Unit,
    private val onError: (IOException) -> Unit,
) : InputStream() {
    private var total = 0L
    private var reported = 0L
    private var ended = false

    override fun read(): Int {
        val r = guard { delegate.read() }
        if (r < 0) end() else advance(1)
        return r
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        val r = guard { delegate.read(b, off, len) }
        if (r < 0) end() else advance(r)
        return r
    }

    override fun available(): Int = delegate.available()

    /** Marks the end; the socket stays open for the acknowledgement. */
    override fun close() {
        if (!ended) end()
    }

    private fun end() {
        if (ended) return
        ended = true
        onBytes(total)
        onEnd()
    }

    private fun advance(n: Int) {
        if (total == 0L) onFirstBytes()
        total += n
        if (total - reported >= STEP) {
            reported = total
            onBytes(total)
        }
    }

    private inline fun <T> guard(block: () -> T): T = try {
        block()
    } catch (e: IOException) {
        onError(e)
        throw e
    }
}

private const val STEP = 64 * 1024L

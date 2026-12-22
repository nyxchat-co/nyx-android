package com.nyx.nyxchat.data.transfer

import com.nyx.nyxchat.domain.transfer.TransferException
import com.nyx.nyxchat.domain.transfer.TransferFailure
import java.io.EOFException
import java.io.IOException
import java.io.OutputStream
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException

/**
 * Handshake framing: a 4 byte big-endian length, then that many bytes. The length is checked
 * against the cap before anything is allocated, and a frame must arrive before the deadline, so a
 * peer that drips bytes cannot hold the session open.
 */
internal object TransferFraming {
    /** Largest handshake frame: a key and a MAC are 32 bytes. */
    const val MAX_HANDSHAKE_FRAME = 64

    fun write(out: OutputStream, payload: ByteArray) {
        val n = payload.size
        out.write(byteArrayOf((n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte()))
        out.write(payload)
        out.flush()
    }

    /**
     * Reads one frame of at most [max] bytes before [deadlineNanos] (a `System.nanoTime` value).
     * Throws [TransferException]: `Protocol` for a bad length, `PeerClosed` on EOF or reset, and
     * [timeoutFailure] when the deadline passes.
     */
    fun read(socket: Socket, max: Int, deadlineNanos: Long, timeoutFailure: TransferFailure, onBytes: () -> Unit = {}): ByteArray {
        try {
            val head = readFully(socket, 4, deadlineNanos, onBytes)
            val len = ((head[0].toInt() and 0xFF) shl 24) or ((head[1].toInt() and 0xFF) shl 16) or ((head[2].toInt() and 0xFF) shl 8) or (head[3].toInt() and 0xFF)
            if (len < 0 || len > max) throw TransferException(TransferFailure.Protocol)
            return readFully(socket, len, deadlineNanos, onBytes)
        } catch (_: SocketTimeoutException) {
            throw TransferException(timeoutFailure)
        } catch (_: EOFException) {
            throw TransferException(TransferFailure.PeerClosed)
        } catch (_: SocketException) {
            throw TransferException(TransferFailure.PeerClosed)
        } catch (e: IOException) {
            throw TransferException(TransferFailure.Io, e)
        }
    }

    private fun readFully(socket: Socket, n: Int, deadlineNanos: Long, onBytes: () -> Unit): ByteArray {
        val buf = ByteArray(n)
        val input = socket.getInputStream()
        var off = 0
        while (off < n) {
            val remainingMs = (deadlineNanos - System.nanoTime()) / 1_000_000L
            if (remainingMs <= 0) throw SocketTimeoutException()
            socket.soTimeout = remainingMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            val r = input.read(buf, off, n - off)
            if (r < 0) throw EOFException()
            onBytes()
            off += r
        }
        return buf
    }
}

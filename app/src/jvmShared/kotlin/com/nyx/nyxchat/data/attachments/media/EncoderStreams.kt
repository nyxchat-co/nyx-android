package com.nyx.nyxchat.data.attachments.media

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream

/**
 * Keeps what an encoder writes in memory, and refuses the byte past [limit]: a re-encoded photo is
 * encrypted straight from memory and never rests on disk as plaintext (`docs/protocols/attachments.md`, "On the device").
 *
 * Each array it outgrows is zeroed once its bytes are copied on, so the only copy is the one
 * [detach] hands over, or [zero] clears. The platform encoder swallows an exception its stream
 * throws and returns false (`Bitmap.compress` clears it in JNI), so [exceeded] says afterwards
 * whether the limit is why it stopped.
 */
internal class CappedBuffer(private val limit: Int, initialCapacity: Int = INITIAL_CAPACITY) : OutputStream() {
    var exceeded = false
        private set

    private var bytes = ByteArray(initialCapacity.coerceIn(1, maxOf(limit, 1)))
    private var size = 0

    override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

    override fun write(b: ByteArray, off: Int, len: Int) {
        if (size.toLong() + len > limit) {
            exceeded = true
            throw IOException("Encoded output over its limit")
        }
        if (size + len > bytes.size) grow(size + len)
        System.arraycopy(b, off, bytes, size, len)
        size += len
    }

    /** What was written, which the returned [EncodedImage] owns from now on; this buffer is left empty. */
    fun detach(): EncodedImage {
        val encoded = EncodedImage(bytes, size)
        bytes = ByteArray(0)
        size = 0
        return encoded
    }

    /** Zeroes what was written. */
    fun zero() {
        bytes.fill(0)
        size = 0
    }

    /** Doubles the array, or more when [needed] asks for it, up to [limit]; the old one is zeroed. */
    private fun grow(needed: Int) {
        val capacity = maxOf(needed.toLong(), bytes.size * 2L).coerceAtMost(limit.toLong()).toInt()
        val grown = bytes.copyOf(capacity)
        bytes.fill(0)
        bytes = grown
    }

    private companion object {
        /** About what a 2 560 px JPEG at quality 82 comes to; a larger output grows from there. */
        const val INITIAL_CAPACITY = 1024 * 1024
    }
}

/**
 * Passes a JPEG to [out] without its APP2 `ICC_PROFILE` segments.
 *
 * The platform's JPEG encoder writes an ICC profile after the JFIF header for every bitmap with a
 * colour space, sRGB included (Skia's `SkJpegEncoder`). The pictures written here are sRGB, which a
 * JPEG without a profile is taken to be, so the segment carries nothing a viewer needs, and the
 * guard admits no APP segment but APP0 ([ContainerMetadataGuard]). Every byte up to the end of the
 * first SOS segment is held and walked; from there on bytes pass straight through. Nothing else is
 * changed: any other segment reaches the guard as the encoder wrote it.
 *
 * A JPEG that does not start with SOI, carries a malformed segment, or holds more than
 * [MAX_HEADER_BYTES] before its first scan fails with an [IOException]; [finish] fails one that
 * ended before its first scan.
 */
internal class IccProfileDroppingStream(private val out: OutputStream) : OutputStream() {
    /** What came before the first scan, until it is complete; null once it was written. */
    private var held: ByteArrayOutputStream? = ByteArrayOutputStream()

    override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

    override fun write(b: ByteArray, off: Int, len: Int) {
        val header = held
        if (header == null) {
            out.write(b, off, len)
            return
        }
        header.write(b, off, len)
        if (header.size() > MAX_HEADER_BYTES) throw IOException("JPEG header too long")
        val bytes = header.toByteArray()
        val scanStart = firstScanEnd(bytes) ?: return
        held = null
        writeWithoutProfiles(bytes, scanStart)
        out.write(bytes, scanStart, bytes.size - scanStart)
    }

    /** Throws when the JPEG ended before its first scan was complete. */
    fun finish() {
        if (held != null) throw IOException("JPEG ended before its first scan")
    }

    override fun flush() = out.flush()

    override fun close() = out.close()

    /** Where the first SOS segment of [bytes] ends, or null when [bytes] do not reach it yet. */
    private fun firstScanEnd(bytes: ByteArray): Int? {
        if (bytes.size < 2) return null
        if (bytes.unsigned(0) != 0xFF || bytes.unsigned(1) != SOI) throw IOException("Not a JPEG")
        var position = 2
        while (true) {
            if (position + 4 > bytes.size) return null
            if (bytes.unsigned(position) != 0xFF) throw IOException("Malformed JPEG segment")
            val marker = bytes.unsigned(position + 1)
            val length = (bytes.unsigned(position + 2) shl 8) or bytes.unsigned(position + 3)
            if (length < 2 || marker == 0xFF) throw IOException("Malformed JPEG segment")
            val end = position + 2 + length
            if (end > bytes.size) return null
            if (marker == SOS) return end
            position = end
        }
    }

    /** Writes SOI and every segment of [bytes] up to [end], except the ICC profile ones. */
    private fun writeWithoutProfiles(bytes: ByteArray, end: Int) {
        out.write(bytes, 0, 2)
        var position = 2
        while (position < end) {
            val marker = bytes.unsigned(position + 1)
            val length = (bytes.unsigned(position + 2) shl 8) or bytes.unsigned(position + 3)
            val segmentEnd = position + 2 + length
            if (!(marker == APP2 && bytes.startsAt(position + 4, ICC_PROFILE, segmentEnd))) out.write(bytes, position, segmentEnd - position)
            position = segmentEnd
        }
    }

    private fun ByteArray.unsigned(index: Int): Int = this[index].toInt() and 0xFF

    private fun ByteArray.startsAt(index: Int, prefix: ByteArray, limit: Int): Boolean = index + prefix.size <= limit && prefix.indices.all { this[index + it] == prefix[it] }

    companion object {
        /** The most a JPEG may hold before its first scan: well past the encoder's tables and profile. */
        const val MAX_HEADER_BYTES = 64 * 1024

        private const val SOI = 0xD8
        private const val SOS = 0xDA
        private const val APP2 = 0xE2

        /** The identifier an ICC profile's APP2 segment starts with, NUL included. */
        private val ICC_PROFILE = "ICC_PROFILE\u0000".toByteArray(Charsets.US_ASCII)
    }
}

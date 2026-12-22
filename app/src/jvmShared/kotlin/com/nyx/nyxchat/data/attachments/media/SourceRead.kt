package com.nyx.nyxchat.data.attachments.media

import com.nyx.nyxchat.data.attachments.crypto.MediaSniffer
import com.nyx.nyxchat.data.attachments.crypto.SniffedType
import java.io.InputStream

/** What reading a picked image into memory came to. */
internal sealed interface SourceRead {
    class Bytes(val bytes: ByteArray, val length: Int, val format: SniffedType) : SourceRead

    class Refused(val reason: ReencodeRefusal) : SourceRead
}

/**
 * The whole of [source] when it is a still-image format of at most [maxSourceBytes]. Of anything
 * else only the head is read; of a source the provider says is too long ([sizeHint]), nothing past
 * the head. What the stream throws reaches the caller, after what was read is zeroed.
 */
internal fun readPickedImage(source: InputStream, sizeHint: Long?, maxSourceBytes: Int): SourceRead {
    val head = ByteArray(MediaSniffer.HEAD_SIZE)
    val headLength = source.readUpTo(head)
    val format = MediaSniffer.sniff(head, headLength)
    if (format !in PhotoSizing.STILL_FORMATS) {
        head.fill(0)
        return SourceRead.Refused(ReencodeRefusal.NOT_AN_IMAGE)
    }
    if (headLength > maxSourceBytes || (sizeHint != null && sizeHint > maxSourceBytes)) {
        head.fill(0)
        return SourceRead.Refused(ReencodeRefusal.SOURCE_TOO_LARGE)
    }

    val initial = (sizeHint ?: INITIAL_BUFFER_BYTES.toLong()).coerceIn(headLength.toLong(), maxSourceBytes.toLong()).toInt()
    var buffer = try {
        ByteArray(maxOf(initial, 1))
    } catch (e: OutOfMemoryError) {
        head.fill(0)
        return SourceRead.Refused(ReencodeRefusal.UNDECODABLE)
    }
    System.arraycopy(head, 0, buffer, 0, headLength)
    head.fill(0)
    var length = headLength
    try {
        while (true) {
            if (length == buffer.size) {
                // Full: one more byte tells the end from a longer source
                val next = source.read()
                if (next < 0) break
                if (length >= maxSourceBytes) {
                    buffer.fill(0)
                    return SourceRead.Refused(ReencodeRefusal.SOURCE_TOO_LARGE)
                }
                buffer = buffer.grown(minOf(maxOf(buffer.size * 2L, INITIAL_BUFFER_BYTES.toLong()), maxSourceBytes.toLong()).toInt())
                buffer[length++] = next.toByte()
                continue
            }
            val count = source.read(buffer, length, minOf(READ_CHUNK_BYTES, buffer.size - length))
            if (count < 0) break
            length += count
        }
    } catch (e: OutOfMemoryError) {
        buffer.fill(0)
        return SourceRead.Refused(ReencodeRefusal.UNDECODABLE)
    } catch (e: Throwable) {
        buffer.fill(0)
        throw e
    }
    return SourceRead.Bytes(buffer, length, format)
}

/** A copy of this array, [size] long; this one is zeroed. */
private fun ByteArray.grown(size: Int): ByteArray = copyOf(size).also { fill(0) }

/** Fills [target] from this stream as far as it goes; how many bytes it read. */
private fun InputStream.readUpTo(target: ByteArray): Int {
    var filled = 0
    while (filled < target.size) {
        val count = read(target, filled, target.size - filled)
        if (count < 0) break
        filled += count
    }
    return filled
}

private const val INITIAL_BUFFER_BYTES = 1024 * 1024
private const val READ_CHUNK_BYTES = 64 * 1024

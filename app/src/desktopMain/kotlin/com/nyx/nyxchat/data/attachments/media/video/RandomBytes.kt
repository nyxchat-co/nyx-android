package com.nyx.nyxchat.data.attachments.media.video

import com.nyx.nyxchat.data.attachments.crypto.BlobChunkReader
import com.nyx.nyxchat.data.attachments.crypto.BlobFormatException
import com.nyx.nyxchat.data.attachments.crypto.NyxBlob
import com.nyx.nyxchat.data.attachments.view.AttachmentViewException
import java.io.Closeable
import java.io.EOFException

/** Positional reads from the content of one file, which a 100 MiB video is never whole in memory for. */
interface RandomBytes : Closeable {
    val size: Long

    /** Fills [count] bytes of [into] from [offset] with the content at [position]; [EOFException] when it ends first. */
    fun read(position: Long, into: ByteArray, offset: Int, count: Int)

    override fun close() = Unit

    companion object {
        /** The content of [file], read in place: the file is the caller's to keep, and is closed with this. */
        fun of(file: java.io.File): RandomBytes = object : RandomBytes {
            private val access = java.io.RandomAccessFile(file, "r")
            override val size: Long = access.length()

            @Synchronized
            override fun read(position: Long, into: ByteArray, offset: Int, count: Int) {
                if (position < 0 || position > size - count) throw EOFException("Range is beyond the content")
                access.seek(position)
                access.readFully(into, offset, count)
            }

            override fun close() = access.close()
        }

        fun of(bytes: ByteArray): RandomBytes = object : RandomBytes {
            override val size: Long = bytes.size.toLong()

            override fun read(position: Long, into: ByteArray, offset: Int, count: Int) {
                if (position < 0 || position > bytes.size - count.toLong()) throw EOFException("Range is beyond the content")
                bytes.copyInto(into, offset, position.toInt(), position.toInt() + count)
            }
        }
    }
}

/**
 * The content of a stored `nyx-blob-1` object through [reader], each chunk authenticated as it is read, the session
 * checked by [requireSession] before each. The last [CACHED_CHUNKS] chunks stay in memory and are zeroed once they leave it
 * and on [close]. A chunk that does not open is [AttachmentViewException.Reason.CORRUPT].
 */
class BlobRandomBytes(
    private val reader: BlobChunkReader,
    private val file: Closeable,
    private val requireSession: () -> Unit,
) : RandomBytes {
    override val size: Long get() = reader.size

    private val chunks = object : LinkedHashMap<Int, ByteArray>(CACHED_CHUNKS * 2, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, ByteArray>): Boolean = (size > CACHED_CHUNKS).also { if (it) eldest.value.fill(0) }
    }

    @Synchronized
    override fun read(position: Long, into: ByteArray, offset: Int, count: Int) {
        if (position < 0 || position > size - count) throw EOFException("Range is beyond the content")
        var at = position
        var written = offset
        while (written < offset + count) {
            val index = reader.chunkIndexOf(at)
            val chunk = chunks.getOrPut(index) { openChunk(index) }
            val inChunk = (at - index.toLong() * NyxBlob.CHUNK_SIZE).toInt()
            val n = minOf(offset + count - written, chunk.size - inChunk)
            if (n <= 0) throw EOFException("A chunk ends early")
            chunk.copyInto(into, written, inChunk, inChunk + n)
            written += n
            at += n
        }
    }

    private fun openChunk(index: Int): ByteArray {
        requireSession()
        return try {
            reader.readChunk(index)
        } catch (e: BlobFormatException) {
            throw AttachmentViewException(AttachmentViewException.Reason.CORRUPT, cause = e)
        } catch (e: EOFException) {
            throw AttachmentViewException(AttachmentViewException.Reason.CORRUPT, cause = e)
        }
    }

    @Synchronized
    override fun close() {
        chunks.values.forEach { it.fill(0) }
        chunks.clear()
        file.close()
    }

    private companion object {
        const val CACHED_CHUNKS = 8
    }
}

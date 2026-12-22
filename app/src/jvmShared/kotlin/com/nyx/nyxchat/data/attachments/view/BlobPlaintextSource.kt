package com.nyx.nyxchat.data.attachments.view

import com.nyx.nyxchat.data.attachments.crypto.BlobChunkReader
import com.nyx.nyxchat.data.attachments.crypto.BlobCipher
import com.nyx.nyxchat.data.attachments.crypto.BlobFormatException
import com.nyx.nyxchat.data.attachments.crypto.BlobRandomAccess
import com.nyx.nyxchat.data.local.database.entity.AttachmentEntity
import okio.Buffer
import okio.Source
import okio.Timeout
import java.io.Closeable
import java.io.EOFException
import java.io.FileNotFoundException
import java.io.RandomAccessFile

/**
 * The content of a stored `nyx-blob-1` object as an Okio [Source], from its first byte: read chunk
 * by chunk through [reader], each chunk authenticated as it is read, and ended after the
 * descriptor's `size` bytes, so no padding comes out. Closing it closes [file].
 *
 * Every chunk is decrypted under the session gate (`docs/protocols/attachments.md`, "On the device"): [requireSession] runs
 * before each one and throws [AttachmentViewException] with
 * [AttachmentViewException.Reason.SESSION_CLOSED] once the session is not usable, so a read that
 * runs past the app lock decrypts nothing more.
 *
 * A chunk that does not open, or a file that ends before it, fails the read with
 * [AttachmentViewException.Reason.CORRUPT]. The chunk in hand is zeroed when the next one replaces
 * it and on [close].
 */
internal class BlobPlaintextSource(
    private val reader: BlobChunkReader,
    private val file: Closeable,
    private val requireSession: () -> Unit,
) : Source {

    private var position = 0L
    private var chunk = EMPTY
    private var offsetInChunk = 0
    private var closed = false

    override fun read(sink: Buffer, byteCount: Long): Long {
        require(byteCount >= 0) { "byteCount < 0" }
        check(!closed) { "closed" }
        if (byteCount == 0L) return 0
        if (offsetInChunk == chunk.size) {
            if (position >= reader.size) return -1
            chunk.fill(0)
            requireSession()
            chunk = readChunk(reader.chunkIndexOf(position))
            offsetInChunk = 0
        }
        val count = minOf(byteCount, (chunk.size - offsetInChunk).toLong()).toInt()
        sink.write(chunk, offsetInChunk, count)
        offsetInChunk += count
        position += count
        return count.toLong()
    }

    private fun readChunk(index: Int): ByteArray = try {
        reader.readChunk(index)
    } catch (e: BlobFormatException) {
        throw AttachmentViewException(AttachmentViewException.Reason.CORRUPT, cause = e)
    } catch (e: EOFException) {
        throw AttachmentViewException(AttachmentViewException.Reason.CORRUPT, cause = e)
    }

    override fun timeout(): Timeout = Timeout.NONE

    override fun close() {
        if (closed) return
        closed = true
        chunk.fill(0)
        file.close()
    }

    companion object {
        private val EMPTY = ByteArray(0)

        /**
         * [item]'s content as a source over its file, through [store], which checks the session
         * before each chunk: the header and the commitment already checked. [item] is
         * [Readability.WHOLE]: the file holds the whole object and the row its key.
         *
         * @throws AttachmentViewException with [AttachmentViewException.Reason.MISSING] when the
         *   file is not there, or [AttachmentViewException.Reason.CORRUPT] when its header does not
         *   open under the key.
         */
        internal fun open(item: AttachmentEntity, store: AttachmentViewStore, cipher: BlobCipher): BlobPlaintextSource {
            val (reader, file) = openReader(item, store, cipher)
            return BlobPlaintextSource(reader, file, store::requireSession)
        }

        /** The chunk reader over [item]'s file, and the open file it reads, which the caller closes; the throws of [open]. */
        internal fun openReader(item: AttachmentEntity, store: AttachmentViewStore, cipher: BlobCipher): Pair<BlobChunkReader, Closeable> {
            val file = try {
                RandomAccessFile(store.fileFor(item.localFile!!), "r")
            } catch (e: FileNotFoundException) {
                // The message names the path: it stays out of the cause
                throw AttachmentViewException(AttachmentViewException.Reason.MISSING)
            }
            try {
                return cipher.openChunkReader(BlobRandomAccess.of(file.channel), item.blobKey!!, item.size, item.paddedSize) to file
            } catch (e: BlobFormatException) {
                file.close()
                throw AttachmentViewException(AttachmentViewException.Reason.CORRUPT, cause = e)
            } catch (e: EOFException) {
                file.close()
                throw AttachmentViewException(AttachmentViewException.Reason.CORRUPT, cause = e)
            } catch (e: Throwable) {
                file.close()
                throw e
            }
        }
    }
}

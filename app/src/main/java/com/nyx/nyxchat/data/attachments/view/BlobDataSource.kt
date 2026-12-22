package com.nyx.nyxchat.data.attachments.view

import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import com.nyx.nyxchat.data.attachments.crypto.BlobChunkReader
import com.nyx.nyxchat.data.attachments.crypto.BlobCipher
import com.nyx.nyxchat.data.attachments.crypto.BlobFormatException
import com.nyx.nyxchat.data.attachments.crypto.BlobRandomAccess
import com.nyx.nyxchat.data.attachments.crypto.MediaSniffer
import com.nyx.nyxchat.data.attachments.crypto.NyxBlob
import com.nyx.nyxchat.data.local.database.entity.AttachmentEntity
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import kotlinx.coroutines.runBlocking
import java.io.EOFException
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile

/**
 * Media3's data source over one item's stored `nyx-blob-1` object (`docs/protocols/attachments.md`, "On the device"): what
 * ExoPlayer reads of a video or a voice note, decrypted as it reads.
 *
 * - **Reading.** [open] maps the requested plaintext position to its chunk, `⌊position / 65 536⌋`;
 *   [read] decrypts chunk by chunk through [BlobCipher]'s chunk reader, which authenticates each
 *   chunk under its index and final flag, and serves at most the item's `size` bytes, so padding
 *   never reaches the player. A chunk that does not open fails the read with
 *   [AttachmentViewException.Reason.CORRUPT]. Only the chunk being read is in memory, and it is
 *   zeroed when the next one replaces it and on [close].
 * - **The sniff.** Every [open] decrypts the first chunk and sniffs it before it serves a byte
 *  : the item must be a video or a voice note, and its bytes the MP4 its kind and claimed
 *   type say ([MediaSniffer.fitsKind]). Anything else fails with
 *   [AttachmentViewException.Reason.TYPE_MISMATCH], before the extractor sees it. The first chunk
 *   stays the chunk in hand, for a read from the start.
 * - **A download in progress.** A video that is `DOWNLOADING` is read from its `.part`, which the
 *   downloader appends to and renames to the finished file once it is verified; the open file
 *   follows the rename. A read past what landed waits: every [POLL_INTERVAL_MS] it checks the
 *   item's row, and it goes on as soon as the chunk is whole. The wait ends with the read failing
 *   when the item leaves `DOWNLOADING` for anything but `AVAILABLE` (`EXPIRED`, `CORRUPT`, a
 *   download stopped back to `REMOTE`), and with [AttachmentViewException.Reason.STALLED] when
 *   nothing lands for [STALL_TIMEOUT_MS]. A seek past the downloaded part therefore waits too. An
 *   interrupt, which is how ExoPlayer cancels a load, ends the wait. A voice note is downloaded
 *   whole first: one still `DOWNLOADING` is not opened.
 * - **What is never opened.** An item with nothing to read (not downloaded, expired, corrupt,
 *   refused, still being prepared), an image or a file, a data spec for another item, and anything
 *   once the session is not usable: [AttachmentViewStore] checks it before every row it reads.
 *
 * Failures are [DataSourceException]s whose cause is an [AttachmentViewException]; their messages
 * name the reason only. One instance serves one load at a time, on ExoPlayer's loader thread, and
 * blocks it while it waits.
 */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
class BlobDataSource internal constructor(
    private val attachmentId: String,
    private val store: AttachmentViewStore,
    private val cipher: BlobCipher,
    private val clock: () -> Long,
    private val sleep: (Long) -> Unit,
) : BaseDataSource(IS_NETWORK) {

    private var uri: Uri? = null
    private var file: RandomAccessFile? = null
    private var reader: BlobChunkReader? = null

    /** Whether the item is still downloading, so a chunk that is not there yet may still land. */
    private var growing = false

    /** The plaintext position of the next byte [read] returns. */
    private var position = 0L
    private var bytesRemaining = 0L

    /** The content of chunk [chunkIndex], the one being read. */
    private var chunk = EMPTY
    private var chunkIndex = -1
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        transferInitializing(dataSpec)
        if (dataSpec.uri != uriFor(attachmentId)) throw failure(AttachmentViewException.Reason.MISSING)
        val item = readItem()
        val kind = PLAYABLE_KINDS.firstOrNull { it.name == item.kind } ?: throw failure(AttachmentViewException.Reason.TYPE_MISMATCH)
        when (item.readability()) {
            Readability.NONE -> throw failure(AttachmentViewException.Reason.NOT_AVAILABLE)
            // Only a video plays while it downloads; a voice note waits until it is whole
            Readability.GROWING -> if (kind == AttachmentKind.VIDEO) growing = true else throw failure(AttachmentViewException.Reason.NOT_AVAILABLE)
            Readability.WHOLE -> growing = false
        }
        // The reader holds what it derived from the key; the row's own copy goes now, not at the next GC
        reader = try {
            openReader(item)
        } finally {
            item.blobKey?.fill(0)
        }
        if (dataSpec.position > item.size) throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        requireFits(kind, item.mediaType)

        position = dataSpec.position
        bytesRemaining = item.size - position
        val bounded = dataSpec.length != C.LENGTH_UNSET.toLong()
        if (bounded) bytesRemaining = minOf(bytesRemaining, dataSpec.length)
        opened = true
        transferStarted(dataSpec)
        return if (bounded) dataSpec.length else bytesRemaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
        val index = (position / NyxBlob.CHUNK_SIZE).toInt()
        moveTo(index)
        val inChunk = (position - index.toLong() * NyxBlob.CHUNK_SIZE).toInt()
        val count = minOf(length.toLong(), (chunk.size - inChunk).toLong(), bytesRemaining).toInt()
        chunk.copyInto(buffer, offset, inChunk, inChunk + count)
        position += count
        bytesRemaining -= count
        bytesTransferred(count)
        return count
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        uri = null
        reader = null
        dropChunk()
        try {
            file?.close()
        } catch (e: IOException) {
            throw DataSourceException(e, PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
        } finally {
            file = null
            if (opened) {
                opened = false
                transferEnded()
            }
        }
    }

    /** The item's row; a missing one, or a session that is not usable, fails the read. */
    private fun readItem(): AttachmentEntity {
        val item = try {
            runBlocking { store.item(attachmentId) }
        } catch (e: AttachmentViewException) {
            throw DataSourceException(e, errorCodeOf(e.reason))
        } catch (e: InterruptedException) {
            // ExoPlayer cancelling the load
            Thread.currentThread().interrupt()
            throw InterruptedIOException("Interrupted while reading the item")
        }
        return item ?: throw failure(AttachmentViewException.Reason.MISSING)
    }

    /**
     * The chunk reader over [item]'s file, its header and commitment checked. While the item
     * downloads, the file and its header may not be there yet: that waits.
     */
    private fun openReader(item: AttachmentEntity): BlobChunkReader {
        val key = item.blobKey ?: throw failure(AttachmentViewException.Reason.MISSING)
        var current = item
        var growth: Growth? = null
        while (true) {
            val handle = file ?: openFile(current)?.also { file = it }
            if (handle != null) {
                try {
                    return cipher.openChunkReader(BlobRandomAccess.of(handle.channel), key, item.size, item.paddedSize)
                } catch (e: EOFException) {
                    if (!growing) throw failure(AttachmentViewException.Reason.CORRUPT, e)
                } catch (e: BlobFormatException) {
                    throw failure(AttachmentViewException.Reason.CORRUPT, e)
                }
            } else if (!growing) {
                throw failure(AttachmentViewException.Reason.MISSING)
            }
            current = (growth ?: Growth().also { growth = it }).await()
        }
    }

    /** The item's finished file, or while it downloads its `.part`; null when neither is there. */
    private fun openFile(item: AttachmentEntity): RandomAccessFile? {
        val name = item.localFile ?: return null
        val candidates = if (growing) listOf(store.fileFor(name), store.partialFileFor(name)) else listOf(store.fileFor(name))
        for (candidate in candidates) {
            try {
                return RandomAccessFile(candidate, "r")
            } catch (e: FileNotFoundException) {
                // Not there, or renamed away a moment ago: the next candidate, or the next wait
            }
        }
        return null
    }

    /**
     * Sniffs the first chunk's head: bytes that are not the MP4 [kind] and [mediaType] say fail the
     * open, the chunk zeroed, before any byte of them is served.
     */
    private fun requireFits(kind: AttachmentKind, mediaType: String) {
        moveTo(0)
        val head = chunk.copyOf(minOf(chunk.size, MediaSniffer.HEAD_SIZE))
        val sniffed = MediaSniffer.sniff(head)
        head.fill(0)
        if (MediaSniffer.fitsKind(kind, mediaType, sniffed)) return
        dropChunk()
        throw failure(AttachmentViewException.Reason.TYPE_MISMATCH)
    }

    /** Makes chunk [index] the one in hand, zeroing the one it replaces. */
    private fun moveTo(index: Int) {
        if (index == chunkIndex) return
        dropChunk()
        chunk = chunkAt(index)
        chunkIndex = index
    }

    private fun dropChunk() {
        chunk.fill(0)
        chunk = EMPTY
        chunkIndex = -1
    }

    /** The content of chunk [index], waiting for it while the item downloads. */
    private fun chunkAt(index: Int): ByteArray {
        val reader = checkNotNull(reader) { "Not open" }
        var growth: Growth? = null
        while (true) {
            try {
                return reader.readChunk(index)
            } catch (e: EOFException) {
                if (!growing) throw failure(AttachmentViewException.Reason.CORRUPT, e)
            } catch (e: BlobFormatException) {
                throw failure(AttachmentViewException.Reason.CORRUPT, e)
            } catch (e: IOException) {
                throw DataSourceException(e, PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
            }
            (growth ?: Growth().also { growth = it }).await()
        }
    }

    /** One wait for the download to land more: the stall timer runs from the last time the file grew. */
    private inner class Growth {
        private var landed = landedBytes()
        private var since = clock()

        /**
         * Waits one poll interval while the item is still downloading, and returns its row as it was
         * before the wait. A row that turned `AVAILABLE` returns at once, for one more read of the
         * now finished file; any other state fails the read, and so does a stall.
         */
        fun await(): AttachmentEntity {
            val item = readItem()
            when (item.readability()) {
                Readability.GROWING -> Unit
                Readability.WHOLE -> {
                    growing = false
                    return item
                }
                Readability.NONE -> throw failure(AttachmentViewException.Reason.NOT_AVAILABLE)
            }
            if (clock() - since >= STALL_TIMEOUT_MS) throw failure(AttachmentViewException.Reason.STALLED)
            try {
                sleep(POLL_INTERVAL_MS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw InterruptedIOException("Interrupted while waiting for the download")
            }
            val now = landedBytes()
            if (now > landed) {
                landed = now
                since = clock()
            }
            return item
        }

        private fun landedBytes(): Long = try {
            file?.length() ?: 0
        } catch (e: IOException) {
            0
        }
    }

    /**
     * Makes the data sources of one item, for its player: every load ExoPlayer starts reads that
     * item, and a data spec for any other is refused.
     */
    class Factory internal constructor(
        private val attachmentId: String,
        private val store: AttachmentViewStore,
        private val cipher: BlobCipher,
        private val clock: () -> Long = SystemClock::elapsedRealtime,
        private val sleep: (Long) -> Unit = { millis -> Thread.sleep(millis) },
    ) : DataSource.Factory {
        override fun createDataSource(): BlobDataSource = BlobDataSource(attachmentId, store, cipher, clock, sleep)
    }

    companion object {
        /** A local file: no network transfer to report to a bandwidth meter. */
        private const val IS_NETWORK = false

        /** The scheme of the URIs [uriFor] makes. */
        const val URI_SCHEME = "nyx-attachment"

        /** How often a read that waits for a download checks the item and its file. */
        const val POLL_INTERVAL_MS = 200L

        /** How long a read waits for a download that lands nothing before it fails. */
        const val STALL_TIMEOUT_MS = 30_000L

        /** The URI of [attachmentId]'s media item: the item's local id, nothing of its blob. */
        fun uriFor(attachmentId: String): Uri = Uri.fromParts(URI_SCHEME, attachmentId, null)

        private val EMPTY = ByteArray(0)

        /** The kinds that play; an image or a file never reaches the extractor. */
        private val PLAYABLE_KINDS = listOf(AttachmentKind.VIDEO, AttachmentKind.VOICE)

        private fun errorCodeOf(reason: AttachmentViewException.Reason): Int = when (reason) {
            AttachmentViewException.Reason.SESSION_CLOSED,
            AttachmentViewException.Reason.MISSING,
            AttachmentViewException.Reason.NOT_AVAILABLE,
            -> PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND
            else -> PlaybackException.ERROR_CODE_IO_UNSPECIFIED
        }

        private fun failure(reason: AttachmentViewException.Reason, cause: Throwable? = null) = DataSourceException(AttachmentViewException(reason, cause = cause), errorCodeOf(reason))
    }
}

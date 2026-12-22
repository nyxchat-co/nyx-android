package com.nyx.nyxchat.data.attachments.view

import com.nyx.nyxchat.data.attachments.AttachmentFileStore
import com.nyx.nyxchat.data.attachments.crypto.BlobBuckets
import com.nyx.nyxchat.data.attachments.crypto.TestJpeg
import com.nyx.nyxchat.data.attachments.transfer.SealedObject
import com.nyx.nyxchat.data.attachments.transfer.sealObject
import com.nyx.nyxchat.data.local.database.entity.AttachmentEntity
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.TransferState
import kotlinx.coroutines.Dispatchers
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/**
 * An [AttachmentViewStore] over rows and thumbnails in memory, with a real [AttachmentFileStore]
 * in [noBackupDir] and items sealed by the real cipher.
 */
internal class FakeViewStore(noBackupDir: File) {

    val rows = ConcurrentHashMap<String, AttachmentEntity>()
    val thumbnails = ConcurrentHashMap<String, ByteArray>()

    /** What the session check answers. */
    @Volatile
    var usable = true

    /** How many rows and thumbnails were read. */
    val reads = AtomicInteger()

    val files = AttachmentFileStore({ emptyList() }, Dispatchers.Unconfined, { noBackupDir })

    val store = AttachmentViewStore(
        readItem = { id ->
            reads.incrementAndGet()
            // A fresh key array per read, as the database gives: the data source zeroes the one it was handed
            rows[id]?.let { row -> row.copy(blobKey = row.blobKey?.copyOf()) }
        },
        readThumbnail = { id ->
            reads.incrementAndGet()
            thumbnails[id]
        },
        fileStore = { files },
        session = { usable },
    )

    /** Seals [content] into [id]'s file and stores its row in [state]. */
    fun putItem(
        id: String,
        content: ByteArray,
        state: TransferState = TransferState.AVAILABLE,
        kind: AttachmentKind = AttachmentKind.IMAGE,
        mediaType: String = "image/jpeg",
        paddedSize: Long = BlobBuckets.pad(content.size.toLong()),
        filename: String? = null,
    ): SealedObject {
        val sealed = sealObject(content, paddedSize = paddedSize)
        files.fileFor(fileName(id)).apply {
            parentFile?.mkdirs()
            writeBytes(sealed.bytes)
        }
        rows[id] = row(id, sealed, state, kind, mediaType).copy(filename = filename)
        return sealed
    }

    /**
     * Seals [content] and stores [id] as `DOWNLOADING`, with the first [landed] bytes of its object
     * in its `.part` (no `.part` at all for null).
     */
    fun putDownloading(id: String, content: ByteArray, landed: Int?, kind: AttachmentKind = AttachmentKind.VIDEO, paddedSize: Long = BlobBuckets.pad(content.size.toLong())): SealedObject {
        val sealed = sealObject(content, paddedSize = paddedSize)
        if (landed != null) {
            files.partialFileFor(fileName(id)).apply {
                parentFile?.mkdirs()
                writeBytes(sealed.bytes.copyOf(landed))
            }
        }
        rows[id] = row(id, sealed, TransferState.DOWNLOADING, kind, if (kind == AttachmentKind.VOICE) "audio/mp4" else "video/mp4")
        return sealed
    }

    fun setState(id: String, state: TransferState) {
        rows[id] = rows.getValue(id).copy(transferState = state.name)
    }

    fun fileName(id: String) = "$id.nyxb"

    private fun row(id: String, sealed: SealedObject, state: TransferState, kind: AttachmentKind, mediaType: String) = AttachmentEntity(
        id = id,
        messageId = "message-$id",
        conversationId = "conversation-1",
        messageTimestamp = 1_000,
        itemIndex = 0,
        kind = kind.name,
        mediaType = mediaType,
        size = sealed.size,
        paddedSize = sealed.paddedSize,
        blobId = "blob-$id",
        blobKey = sealed.key,
        digest = sealed.digest,
        localFile = fileName(id),
        transferState = state.name,
    )
}

/** [size] bytes that sniff as a JPEG: a JPEG header, then random bytes. */
internal fun jpegContent(size: Int, seed: Int = 1): ByteArray {
    val head = TestJpeg.header(64, 48)
    return head + Random(seed).nextBytes(size - head.size)
}

/**
 * [size] bytes that sniff by [brand]: an `ftyp` box with that major brand (`isom`, an MP4, by
 * default), then random bytes.
 */
internal fun mp4Content(size: Int, seed: Int = 3, brand: String = "isom"): ByteArray {
    val ftyp = byteArrayOf(0, 0, 0, 24) + "ftyp$brand".toByteArray(Charsets.ISO_8859_1) + byteArrayOf(0, 0, 2, 0) + "isomiso2".toByteArray(Charsets.ISO_8859_1)
    return ftyp + Random(seed).nextBytes(size - ftyp.size)
}

/** [size] random bytes. */
internal fun randomContent(size: Int, seed: Int = 2): ByteArray = Random(seed).nextBytes(size)

package com.nyx.nyxchat.domain.devices

import java.io.File
import java.io.IOException

/** Cuts the link archive into the chunks of `snapshot` items (protocol 7.7). */
object SnapshotChunker {

    fun split(id: String, archive: ByteArray, chunkBytes: Int = LinkItems.CHUNK_BYTES): List<SnapshotChunk> {
        val count = maxOf(1, (archive.size + chunkBytes - 1) / chunkBytes)
        return (0 until count).map { seq ->
            val from = seq * chunkBytes
            SnapshotChunk(id, seq, last = seq == count - 1, data = archive.copyOfRange(from, minOf(archive.size, from + chunkBytes)))
        }
    }
}

/** What taking one chunk led to. */
sealed interface SnapshotStep {
    /** The chunk was the next one; more are to come. */
    data object Progress : SnapshotStep

    /** The last chunk arrived: [file] holds the whole archive and is the caller's to read and delete. */
    class Complete(val file: File) : SnapshotStep

    /** The chunk could not be written, so the snapshot cannot be whole: the disk takes no more. */
    data object NoSpace : SnapshotStep

    /** The chunk is not the next of the snapshot being received, or the snapshot grew past its bound: it is dropped. */
    data object Ignored : SnapshotStep
}

/**
 * Puts the chunks of one snapshot back together in a file. A snapshot starts at `seq` 0 and goes on
 * in order: a chunk of another snapshot, a repeat or a gap is dropped, and the sender's items arrive
 * in order over the link pair, so nothing else is ever expected. The `seq` 0 of another snapshot begins again.
 * Bounded by [maxBytes], so a peer cannot fill the disk.
 */
class SnapshotAssembler(private val file: () -> File, private val maxBytes: Long = MAX_BYTES) {

    private var id: String? = null
    private var next = 0
    private var size = 0L

    fun take(chunk: SnapshotChunk): SnapshotStep {
        if (chunk.seq == 0 && chunk.id != id) {
            reset()
            id = chunk.id
        } else if (chunk.id != id || chunk.seq != next) {
            return SnapshotStep.Ignored
        }
        if (size + chunk.data.size > maxBytes) {
            reset()
            return SnapshotStep.Ignored
        }
        val target = file()
        try {
            if (chunk.seq == 0) target.parentFile?.mkdirs()
            java.io.FileOutputStream(target, chunk.seq != 0).use { it.write(chunk.data) }
        } catch (e: IOException) {
            reset()
            return SnapshotStep.NoSpace
        }
        size += chunk.data.size
        next = chunk.seq + 1
        if (!chunk.last) return SnapshotStep.Progress
        id = null
        next = 0
        size = 0
        return SnapshotStep.Complete(target)
    }

    /** Forgets the snapshot in progress and removes what was written of it. */
    fun reset() {
        id = null
        next = 0
        size = 0
        file().delete()
    }

    companion object {
        /** The largest archive taken: contacts, groups and settings, never messages. */
        const val MAX_BYTES = 64L * 1024 * 1024
    }
}

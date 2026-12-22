package com.nyx.nyxchat.data.attachments.media

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer

/**
 * Puts the moov of an MP4 the transcoder wrote ahead of its samples, in place (`docs/protocols/attachments.md`, "On the device":
 * a receiver plays a video while it downloads only when the moov, the index of every
 * sample, comes first).
 *
 * The transcoder's muxer reserves 400 000 bytes after the ftyp for the moov and writes it there
 * while it fits. Its sample tables grow with every sample: 4 bytes a frame in `stsz`, about 8 more
 * in `stts` when a camera's timestamps are uneven, 4 an AAC frame. The moov of a long video, or of
 * a 60 fps one, outgrows the reserve; Media3 1.11.1 then leaves the reserve as a zeroed `free` box
 * and writes the moov after the mdat. [moveMoovFirst] turns that file, ftyp, `free` or `skip`
 * boxes, mdat, moov, into ftyp, moov, mdat: the padding goes, the mdat moves by what the moov takes
 * beyond it, and every chunk offset in the moov (`stco`, `co64`) moves with it. Nothing else of
 * the file changes. A file whose moov already comes before its mdat is left as it is.
 *
 * The moov is read into memory, at most [MAX_MOOV_BYTES]; the mdat is moved in pieces of
 * [MOVE_CHUNK_BYTES], with the caller's checkpoint run before each. While the mdat moves the file
 * is not a playable MP4: a move stopped there leaves it to the caller to delete, as a stopped
 * transcode's output is.
 */
internal object Mp4MoovFirst {

    /**
     * Whether [file]'s moov comes before its mdat once this returns: moved there, or there already.
     * False for a layout other than ftyp, padding, mdat, moov, or a moov whose chunk offsets do not
     * all point into the mdat; such a file is left untouched. [checkpoint] runs before each piece
     * of the mdat moves and throws to stop the move. An I/O failure throws.
     */
    fun moveMoovFirst(file: File, checkpoint: () -> Unit, chunkBytes: Int = MOVE_CHUNK_BYTES): Boolean = RandomAccessFile(file, "rw").use { move(it, checkpoint, chunkBytes) }

    /** A top-level box: its type, where it starts, where its content starts, and where it ends. */
    private class Box(val type: String, val start: Long, val content: Long, val end: Long) {
        val size: Long get() = end - start
    }

    private fun move(file: RandomAccessFile, checkpoint: () -> Unit, chunkBytes: Int): Boolean {
        val boxes = topLevel(file) ?: return false
        val moov = boxes.singleOrNull { it.type == "moov" } ?: return false
        val mdat = boxes.singleOrNull { it.type == "mdat" } ?: return false
        if (boxes.first().type != "ftyp") return false
        if (moov.start < mdat.start) return true
        // As the muxer leaves a moov that outgrew its reserve: ftyp, the reserve, mdat, moov
        if (boxes.size < 3 || boxes[boxes.size - 1] !== moov || boxes[boxes.size - 2] !== mdat) return false
        if (boxes.subList(1, boxes.size - 2).any { it.type !in PADDING }) return false
        if (moov.size > MAX_MOOV_BYTES) return false

        val ftyp = boxes.first()
        val moved = ftyp.end + moov.size
        val delta = moved - mdat.start
        val bytes = ByteArray(moov.size.toInt())
        try {
            file.seek(moov.start)
            file.readFully(bytes)
            if (!shiftChunkOffsets(bytes, delta, mdat.content..mdat.end)) return false
            moveRange(file, mdat.start, moved, mdat.size, checkpoint, chunkBytes)
            file.seek(ftyp.end)
            file.write(bytes)
            file.setLength(moved + mdat.size)
            return true
        } finally {
            bytes.fill(0)
        }
    }

    /** The top-level boxes of [file], in order; null when one runs past the end or is shorter than its header. */
    private fun topLevel(file: RandomAccessFile): List<Box>? {
        val length = file.length()
        val header = ByteArray(LARGE_HEADER_SIZE)
        val buffer = ByteBuffer.wrap(header)
        val boxes = ArrayList<Box>()
        var position = 0L
        while (position < length) {
            if (length - position < HEADER_SIZE) return null
            file.seek(position)
            file.readFully(header, 0, HEADER_SIZE)
            val type = String(header, 4, 4, Charsets.ISO_8859_1)
            val (size, headerSize) = when (val size32 = buffer.getInt(0).toLong() and UINT32_MAX) {
                LARGE_SIZE -> {
                    if (length - position < LARGE_HEADER_SIZE) return null
                    file.readFully(header, HEADER_SIZE, LARGE_HEADER_SIZE - HEADER_SIZE)
                    buffer.getLong(HEADER_SIZE) to LARGE_HEADER_SIZE
                }
                TO_THE_END -> (length - position) to HEADER_SIZE
                else -> size32 to HEADER_SIZE
            }
            // A 64-bit size past Long.MAX_VALUE reads as negative
            if (size < headerSize || size > length - position) return null
            boxes += Box(type, position, position + headerSize, position + size)
            position += size
        }
        return boxes.takeIf { it.isNotEmpty() }
    }

    /**
     * Adds [delta] to every chunk offset of [moov], a whole moov box: one `stco` or `co64` in each
     * track's `mdia/minf/stbl`. False, with [moov] partly patched, when a box runs past its parent,
     * a track has no such table or two, or an offset is outside [samples] or would not fit its table.
     */
    private fun shiftChunkOffsets(moov: ByteArray, delta: Long, samples: LongRange): Boolean {
        val buffer = ByteBuffer.wrap(moov)
        val header = if (buffer.getInt(0).toLong() and UINT32_MAX == LARGE_SIZE) LARGE_HEADER_SIZE else HEADER_SIZE
        val tables = shiftUnder(buffer, header, moov.size, delta, samples) ?: return false
        return tables > 0
    }

    /** Shifts the chunk offsets of the boxes from [from] to [to]; how many tables it shifted, or null for a malformed one. */
    private fun shiftUnder(buffer: ByteBuffer, from: Int, to: Int, delta: Long, samples: LongRange): Int? {
        var tables = 0
        var position = from
        while (position < to) {
            if (to - position < HEADER_SIZE) return null
            val type = String(buffer.array(), position + 4, 4, Charsets.ISO_8859_1)
            val (size, headerSize) = when (val size32 = buffer.getInt(position).toLong() and UINT32_MAX) {
                LARGE_SIZE -> if (to - position < LARGE_HEADER_SIZE) return null else buffer.getLong(position + HEADER_SIZE) to LARGE_HEADER_SIZE
                TO_THE_END -> return null
                else -> size32 to HEADER_SIZE
            }
            if (size < headerSize || size > to - position) return null
            val end = position + size.toInt()
            val content = position + headerSize
            when (type) {
                "trak" -> if (shiftUnder(buffer, content, end, delta, samples) == 1) tables++ else return null
                in TRACK_CONTAINERS -> tables += shiftUnder(buffer, content, end, delta, samples) ?: return null
                "stco" -> if (shiftEntries(buffer, content, end, Int.SIZE_BYTES, delta, samples)) tables++ else return null
                "co64" -> if (shiftEntries(buffer, content, end, Long.SIZE_BYTES, delta, samples)) tables++ else return null
            }
            position = end
        }
        return tables
    }

    /** The entries of an `stco` ([width] 4) or a `co64` ([width] 8) whose content runs from [content] to [end], each moved by [delta]. */
    private fun shiftEntries(buffer: ByteBuffer, content: Int, end: Int, width: Int, delta: Long, samples: LongRange): Boolean {
        if (end - content < FULL_BOX_AND_COUNT) return false
        val count = buffer.getInt(content + FULL_BOX_FIELDS).toLong() and UINT32_MAX
        if (count * width > end - content - FULL_BOX_AND_COUNT) return false
        for (index in 0 until count.toInt()) {
            val at = content + FULL_BOX_AND_COUNT + index * width
            val offset = if (width == Int.SIZE_BYTES) buffer.getInt(at).toLong() and UINT32_MAX else buffer.getLong(at)
            if (offset !in samples) return false
            val shifted = offset + delta
            if (width == Int.SIZE_BYTES) {
                if (shifted !in 0..UINT32_MAX) return false
                buffer.putInt(at, shifted.toInt())
            } else {
                buffer.putLong(at, shifted)
            }
        }
        return true
    }

    /**
     * Copies the [length] bytes at [from] to [to] within [file], the two ranges overlapping or not:
     * from the end down when it moves them up, so no byte is overwritten before it is read. The
     * buffer is zeroed after.
     */
    private fun moveRange(file: RandomAccessFile, from: Long, to: Long, length: Long, checkpoint: () -> Unit, chunkBytes: Int) {
        if (from == to) return
        val buffer = ByteArray(chunkBytes)
        try {
            var done = 0L
            while (done < length) {
                checkpoint()
                val count = minOf(chunkBytes.toLong(), length - done).toInt()
                val offset = if (to > from) length - done - count else done
                file.seek(from + offset)
                file.readFully(buffer, 0, count)
                file.seek(to + offset)
                file.write(buffer, 0, count)
                done += count
            }
        } finally {
            buffer.fill(0)
        }
    }

    /** The largest moov this moves: a 15-minute 60 fps video's comes to about 1 MB. */
    const val MAX_MOOV_BYTES = 16L * 1024 * 1024

    /** How much of the mdat moves between two checkpoints. */
    const val MOVE_CHUNK_BYTES = 1024 * 1024

    private const val HEADER_SIZE = 8
    private const val LARGE_HEADER_SIZE = 16
    private const val LARGE_SIZE = 1L
    private const val TO_THE_END = 0L
    private const val UINT32_MAX = 0xFFFF_FFFFL

    /** A full box's version and flags. */
    private const val FULL_BOX_FIELDS = 4

    /** A full box's version and flags, then a 32-bit entry count. */
    private const val FULL_BOX_AND_COUNT = 8

    /** The boxes between a `trak` and its chunk offsets. */
    private val TRACK_CONTAINERS = setOf("mdia", "minf", "stbl")

    /** What may sit between the ftyp and the mdat: the emptied reserve. */
    private val PADDING = setOf("free", "skip")
}

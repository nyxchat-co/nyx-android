package com.nyx.nyxchat.data.attachments.media

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer

/**
 * Takes what an OS encoder wrote into its MP4 out of it, in place and without changing the file's size or any sample
 * (`docs/protocols/attachments.md`, "On the device"), so that [ContainerMetadataGuard.checkMp4] passes it:
 * - the creation and modification time of every mvhd, tkhd and mdhd become zero;
 * - every `udta`, `meta` and `uuid` box, wherever it sits, becomes a `free` box of zeros, and so does what an existing `free` or
 *   `skip` box held;
 * - the 32-byte compressor name of each visual sample entry and the name of each `hdlr`, which carry an encoder's or a
 *   platform's own label, are zeroed.
 *
 * The moov is then put ahead of the samples ([Mp4MoovFirst]) when it is not there already. What the bitstream itself
 * carries, such as an encoder's SEI, is not touched.
 */
object Mp4Scrub {

    /**
     * Scrubs [file], moves its moov first and checks it: [GuardResult.Clean] when it is a file the guard takes, and what it
     * refused otherwise. A box that runs past its parent, or a moov larger than [Mp4MoovFirst.MAX_MOOV_BYTES], is refused
     * and the file is left as far as it got. [checkpoint] runs before each piece of the samples moves and throws to stop it.
     */
    fun scrub(file: File, checkpoint: () -> Unit): GuardResult {
        if (!RandomAccessFile(file, "rw").use { clean(it) }) return GuardResult.Rejected("malformed box")
        if (!Mp4MoovFirst.moveMoovFirst(file, checkpoint)) return GuardResult.Rejected("layout")
        return ContainerMetadataGuard.checkMp4(file)
    }

    /** Every top-level box of [file], cleaned; false when one does not parse. */
    private fun clean(file: RandomAccessFile): Boolean {
        val length = file.length()
        val header = ByteArray(LARGE_HEADER_SIZE)
        var position = 0L
        while (position < length) {
            if (length - position < HEADER_SIZE) return false
            file.seek(position)
            file.readFully(header, 0, HEADER_SIZE)
            val type = String(header, 4, 4, Charsets.ISO_8859_1)
            val (size, headerSize) = when (val size32 = ByteBuffer.wrap(header).getInt(0).toLong() and UINT32_MAX) {
                LARGE_SIZE -> {
                    if (length - position < LARGE_HEADER_SIZE) return false
                    file.readFully(header, HEADER_SIZE, LARGE_HEADER_SIZE - HEADER_SIZE)
                    ByteBuffer.wrap(header).getLong(HEADER_SIZE) to LARGE_HEADER_SIZE
                }
                TO_THE_END -> (length - position) to HEADER_SIZE
                else -> size32 to HEADER_SIZE
            }
            if (size < headerSize || size > length - position) return false
            when (type) {
                "moov" -> if (!cleanMoov(file, position, size)) return false
                in BLANKED, in PADDING -> blank(file, position, headerSize, size)
            }
            position += size
        }
        return true
    }

    private fun cleanMoov(file: RandomAccessFile, start: Long, size: Long): Boolean {
        if (size > Mp4MoovFirst.MAX_MOOV_BYTES) return false
        val bytes = ByteArray(size.toInt())
        try {
            file.seek(start)
            file.readFully(bytes)
            val header = if (ByteBuffer.wrap(bytes).getInt(0).toLong() and UINT32_MAX == LARGE_SIZE) LARGE_HEADER_SIZE else HEADER_SIZE
            if (!cleanBoxes(ByteBuffer.wrap(bytes), header, bytes.size)) return false
            file.seek(start)
            file.write(bytes)
            return true
        } finally {
            bytes.fill(0)
        }
    }

    /** The top-level box at [start] of [file] as a zeroed `free` box. */
    private fun blank(file: RandomAccessFile, start: Long, headerSize: Int, size: Long) {
        file.seek(start + TYPE_OFFSET)
        file.write(FREE)
        file.seek(start + headerSize)
        val zeros = ByteArray(minOf(size - headerSize, ZERO_CHUNK.toLong()).toInt())
        var left = size - headerSize
        while (left > 0) {
            val count = minOf(left, zeros.size.toLong()).toInt()
            file.write(zeros, 0, count)
            left -= count
        }
    }

    /** The boxes from [from] to [to] of [buffer], and what they hold, cleaned; false when one does not parse. */
    private fun cleanBoxes(buffer: ByteBuffer, from: Int, to: Int): Boolean {
        var position = from
        while (position < to) {
            if (to - position < HEADER_SIZE) return false
            val (size, headerSize) = when (val size32 = buffer.getInt(position).toLong() and UINT32_MAX) {
                LARGE_SIZE -> if (to - position < LARGE_HEADER_SIZE) return false else buffer.getLong(position + HEADER_SIZE) to LARGE_HEADER_SIZE
                TO_THE_END -> return false
                else -> size32 to HEADER_SIZE
            }
            if (size < headerSize || size > to - position) return false
            val end = position + size.toInt()
            val content = position + headerSize
            val type = String(buffer.array(), position + 4, 4, Charsets.ISO_8859_1)
            val clean = when (type) {
                in BLANKED, in PADDING -> {
                    FREE.copyInto(buffer.array(), position + TYPE_OFFSET)
                    buffer.array().fill(0, content, end)
                    true
                }
                "mvhd", "tkhd", "mdhd" -> zeroTimes(buffer, content, end)
                "hdlr" -> {
                    if (end - content >= HANDLER_NAME_OFFSET) buffer.array().fill(0, content + HANDLER_NAME_OFFSET, end)
                    true
                }
                "stsd" -> cleanSampleEntries(buffer, content, end)
                in CONTAINERS -> cleanBoxes(buffer, content, end)
                else -> true
            }
            if (!clean) return false
            position = end
        }
        return true
    }

    /** The sample entries of the `stsd` whose content runs from [content] to [end]: the compressor name, and the boxes after the fixed fields. */
    private fun cleanSampleEntries(buffer: ByteBuffer, content: Int, end: Int): Boolean {
        if (end - content < FULL_BOX_AND_COUNT) return false
        var position = content + FULL_BOX_AND_COUNT
        while (position < end) {
            if (end - position < HEADER_SIZE) return false
            val size = buffer.getInt(position).toLong() and UINT32_MAX
            if (size < HEADER_SIZE || size > end - position) return false
            val entryEnd = position + size.toInt()
            val fields = when (String(buffer.array(), position + 4, 4, Charsets.ISO_8859_1)) {
                in VISUAL_SAMPLE_ENTRIES -> VISUAL_SAMPLE_ENTRY_FIELDS
                in AUDIO_SAMPLE_ENTRIES -> AUDIO_SAMPLE_ENTRY_FIELDS
                else -> -1
            }
            if (fields > 0) {
                if (size < HEADER_SIZE + fields) return false
                if (fields == VISUAL_SAMPLE_ENTRY_FIELDS) buffer.array().fill(0, position + COMPRESSOR_NAME_OFFSET, position + COMPRESSOR_NAME_OFFSET + COMPRESSOR_NAME_SIZE)
                if (!cleanBoxes(buffer, position + HEADER_SIZE + fields, entryEnd)) return false
            }
            position = entryEnd
        }
        return true
    }

    /** The creation and modification time of the mvhd, tkhd or mdhd between [content] and [end]: 32 bits each in version 0, 64 in version 1. */
    private fun zeroTimes(buffer: ByteBuffer, content: Int, end: Int): Boolean {
        val width = when (buffer.get(content).toInt()) {
            0 -> Int.SIZE_BYTES
            1 -> Long.SIZE_BYTES
            else -> return false
        }
        if (content + FULL_BOX_FIELDS + 2 * width > end) return false
        buffer.array().fill(0, content + FULL_BOX_FIELDS, content + FULL_BOX_FIELDS + 2 * width)
        return true
    }

    private const val HEADER_SIZE = 8
    private const val TYPE_OFFSET = 4
    private const val LARGE_HEADER_SIZE = 16
    private const val LARGE_SIZE = 1L
    private const val TO_THE_END = 0L
    private const val UINT32_MAX = 0xFFFF_FFFFL
    private const val ZERO_CHUNK = 16 * 1024

    private const val FULL_BOX_FIELDS = 4
    private const val FULL_BOX_AND_COUNT = 8

    /** A `hdlr`'s version and flags, the predefined field, the handler type and 12 reserved bytes, then its name. */
    private const val HANDLER_NAME_OFFSET = 24

    /** The sample entry's 8 bytes, then the visual fields up to and including the compressor name's 32 bytes. */
    private const val VISUAL_SAMPLE_ENTRY_FIELDS = 78
    private const val AUDIO_SAMPLE_ENTRY_FIELDS = 28
    private const val COMPRESSOR_NAME_OFFSET = 50
    private const val COMPRESSOR_NAME_SIZE = 32

    private val FREE = "free".toByteArray(Charsets.ISO_8859_1)

    private val BLANKED = setOf("udta", "meta", "uuid")
    private val PADDING = setOf("free", "skip")
    private val CONTAINERS = setOf("trak", "mdia", "minf", "stbl", "edts", "dinf", "mvex", "tref")
    private val VISUAL_SAMPLE_ENTRIES = setOf("avc1", "avc3", "hvc1", "hev1", "av01", "vp09", "mp4v")
    private val AUDIO_SAMPLE_ENTRIES = setOf("mp4a")
}

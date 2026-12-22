package com.nyx.nyxchat.data.attachments.media

import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.Locale

/** What [ContainerMetadataGuard] found in a file the app produced. */
sealed interface GuardResult {
    /** Nothing but what the format needs to show the picture. */
    data object Clean : GuardResult

    /**
     * Something that must not leave the device: [found] names a segment (`APP1`, `COM`), a chunk
     * (`tEXt`) or a structural problem, never a value from it.
     */
    data class Rejected(val found: String) : GuardResult
}

/**
 * The last check on a file the app produced, before it is encrypted (`docs/protocols/attachments.md`, "On the device", "Guard
 * before encryption"). A rejection means the encoder or its configuration regressed: the item is
 * not sent, in any conversation kind.
 *
 * Images ([checkImage]):
 * - **JPEG.** Every marker from SOI to EOI is walked, the entropy-coded data of each scan skipped
 *   (stuffed `FF 00` bytes and the restart markers stay inside it). Only SOI, APP0, DQT, SOF0–SOF15,
 *   DHT, DRI, SOS and EOI may appear, and APP0 only as the bare 14-byte JFIF header with no
 *   thumbnail. Any APP1–APP15, COM or other marker is a rejection, wherever it sits, and so is
 *   anything after EOI, a stream that ends first, and one with no frame or no scan.
 * - **PNG.** Every chunk from IHDR to IEND is walked: `tEXt`, `iTXt`, `zTXt`, `eXIf` and `tIME`
 *   are rejections, and so is a first chunk other than IHDR, anything after IEND and a stream that
 *   ends first.
 * - Anything else is a rejection.
 *
 * Voice notes and video ([checkMp4]) are walked box by box ([Mp4Check]): the creation and
 * modification times of mvhd and of every track's tkhd and mdhd must be zero, no `udta`, `meta`
 * or `uuid` box may sit anywhere, and a `free` or `skip` box holds zeros only.
 *
 * It reads headers, lengths and padding only and holds nothing in proportion to the file.
 */
object ContainerMetadataGuard {

    /** Reads [file]'s box tree; see [Mp4Check]. */
    fun checkMp4(file: File): GuardResult = try {
        RandomAccessFile(file, "r").use { Mp4Check(it).run() }
    } catch (e: Mp4Refusal) {
        GuardResult.Rejected(e.found)
    } catch (e: EOFException) {
        GuardResult.Rejected("truncated")
    } catch (e: IOException) {
        GuardResult.Rejected("unreadable")
    }

    fun checkImage(bytes: ByteArray): GuardResult = checkImage(ByteArrayInputStream(bytes))

    fun checkImage(file: File): GuardResult = file.inputStream().use { checkImage(it) }

    /** Reads [input] to its end; the caller closes it. */
    fun checkImage(input: InputStream): GuardResult {
        val stream = BufferedInputStream(input, BUFFER_SIZE)
        return try {
            val first = stream.read()
            val second = stream.read()
            when {
                first == 0xFF && second == SOI -> checkJpeg(stream)
                first == PNG_SIGNATURE[0] && second == PNG_SIGNATURE[1] -> checkPng(stream)
                else -> GuardResult.Rejected("not a JPEG or a PNG")
            }
        } catch (e: EOFException) {
            GuardResult.Rejected("truncated")
        } catch (e: IOException) {
            GuardResult.Rejected("unreadable")
        }
    }

    // JPEG

    private const val SOI = 0xD8
    private const val EOI = 0xD9
    private const val SOS = 0xDA
    private const val DQT = 0xDB
    private const val DRI = 0xDD
    private const val DHT = 0xC4
    private const val APP0 = 0xE0
    private const val COM = 0xFE

    /** The JFIF APP0 payload: "JFIF\0", version, units, two densities, and a 0 x 0 thumbnail. */
    private const val JFIF_PAYLOAD_SIZE = 14
    private val JFIF_IDENTIFIER = byteArrayOf(0x4A, 0x46, 0x49, 0x46, 0x00)

    /** After SOI: walks every marker, and the entropy-coded data after each SOS, to EOI. */
    private fun checkJpeg(stream: InputStream): GuardResult {
        var frame = false
        var scan = false
        var marker = nextMarker(stream)
        while (true) {
            when {
                marker == EOI -> {
                    if (stream.read() != -1) return GuardResult.Rejected("data after EOI")
                    return if (frame && scan) GuardResult.Clean else GuardResult.Rejected("no picture")
                }
                marker == SOS -> {
                    if (!frame) return GuardResult.Rejected("scan before frame")
                    skipSegment(stream)
                    scan = true
                    marker = markerAfterScan(stream)
                    continue
                }
                marker == APP0 -> if (!isBareJfif(stream)) return GuardResult.Rejected("APP0")
                marker == DQT || marker == DHT || marker == DRI -> skipSegment(stream)
                isStartOfFrame(marker) -> {
                    frame = true
                    skipSegment(stream)
                }
                else -> return GuardResult.Rejected(nameOf(marker))
            }
            marker = nextMarker(stream)
        }
    }

    /** The marker that starts the next segment: `FF`, any fill bytes, then the marker. */
    private fun nextMarker(stream: InputStream): Int {
        if (stream.readByte() != 0xFF) throw IOException("No marker")
        var marker = stream.readByte()
        while (marker == 0xFF) marker = stream.readByte()
        return marker
    }

    /** Skips a scan's entropy-coded data and returns the marker that ends it. */
    private fun markerAfterScan(stream: InputStream): Int {
        while (true) {
            if (stream.readByte() != 0xFF) continue
            var next = stream.readByte()
            while (next == 0xFF) next = stream.readByte()
            // A stuffed zero and the restart markers belong to the scan
            if (next == 0x00 || next in RST0..RST7) continue
            return next
        }
    }

    private const val RST0 = 0xD0
    private const val RST7 = 0xD7

    private fun skipSegment(stream: InputStream) {
        val length = segmentLength(stream)
        stream.skipFully(length - 2L)
    }

    private fun segmentLength(stream: InputStream): Int {
        val length = (stream.readByte() shl 8) or stream.readByte()
        if (length < 2) throw IOException("Bad segment length")
        return length
    }

    /** Reads an APP0 segment: whether it is exactly the JFIF header with no thumbnail. */
    private fun isBareJfif(stream: InputStream): Boolean {
        val length = segmentLength(stream)
        val payload = ByteArray(length - 2)
        stream.readFully(payload)
        if (payload.size != JFIF_PAYLOAD_SIZE) return false
        if (!payload.copyOf(JFIF_IDENTIFIER.size).contentEquals(JFIF_IDENTIFIER)) return false
        // The thumbnail's width and height
        return payload[12].toInt() == 0 && payload[13].toInt() == 0
    }

    /** SOF0–SOF15, except DHT (C4), JPG (C8) and DAC (CC), which share the range. */
    private fun isStartOfFrame(marker: Int): Boolean = marker in 0xC0..0xCF && marker != DHT && marker != 0xC8 && marker != 0xCC

    private fun nameOf(marker: Int): String = when (marker) {
        in 0xE1..0xEF -> "APP${marker - APP0}"
        COM -> "COM"
        else -> "FF" + Integer.toHexString(marker).uppercase(Locale.ROOT)
    }

    // PNG

    private val PNG_SIGNATURE = intArrayOf(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

    private val FORBIDDEN_CHUNKS = setOf("tEXt", "iTXt", "zTXt", "eXIf", "tIME")

    /** After the signature's first two bytes: walks every chunk to IEND. */
    private fun checkPng(stream: InputStream): GuardResult {
        for (index in 2 until PNG_SIGNATURE.size) {
            if (stream.readByte() != PNG_SIGNATURE[index]) return GuardResult.Rejected("not a PNG")
        }
        val header = ByteArray(CHUNK_HEADER_SIZE)
        var first = true
        while (true) {
            stream.readFully(header)
            val length = ((header[0].toLong() and 0xFF) shl 24) or ((header[1].toLong() and 0xFF) shl 16) or
                ((header[2].toLong() and 0xFF) shl 8) or (header[3].toLong() and 0xFF)
            if (length > MAX_CHUNK_LENGTH || (4 until CHUNK_HEADER_SIZE).any { !isAsciiLetter(header[it]) }) return GuardResult.Rejected("malformed chunk")
            val type = String(header, 4, 4, Charsets.US_ASCII)
            if (first && type != "IHDR") return GuardResult.Rejected("no IHDR")
            first = false
            if (type in FORBIDDEN_CHUNKS) return GuardResult.Rejected(type)
            // The data and the CRC
            stream.skipFully(length + 4)
            if (type == "IEND") return if (stream.read() == -1) GuardResult.Clean else GuardResult.Rejected("data after IEND")
        }
    }

    /** A chunk's length and type. */
    private const val CHUNK_HEADER_SIZE = 8

    /** PNG's own limit on a chunk length, 2^31 − 1. */
    private const val MAX_CHUNK_LENGTH = 0x7FFF_FFFFL

    private fun isAsciiLetter(byte: Byte): Boolean = byte.toInt().toChar().let { it in 'a'..'z' || it in 'A'..'Z' }

    // reading

    private const val BUFFER_SIZE = 16 * 1024

    private fun InputStream.readByte(): Int {
        val value = read()
        if (value < 0) throw EOFException()
        return value
    }

    private fun InputStream.readFully(target: ByteArray) {
        var filled = 0
        while (filled < target.size) {
            val count = read(target, filled, target.size - filled)
            if (count < 0) throw EOFException()
            filled += count
        }
    }

    private fun InputStream.skipFully(count: Long) {
        var left = count
        while (left > 0) {
            val skipped = skip(left)
            if (skipped > 0) {
                left -= skipped
            } else {
                // skip() may return 0 before the end; a read tells the end apart
                if (read() < 0) throw EOFException()
                left--
            }
        }
    }
}

/** What [Mp4Check] refused, named as [GuardResult.Rejected.found] names it; no stack trace, it is not an error. */
private class Mp4Refusal(val found: String) : Exception(null, null, false, false)

/**
 * One walk over the box tree of an MP4 the app produced, for [ContainerMetadataGuard.checkMp4]
 * (`docs/protocols/attachments.md`, "On the device"):
 * - the file starts with `ftyp` and holds one `moov` and an `mdat`, in either order: a voice note
 *   has its moov at the end, a video its moov first, in the streamable layout (ftyp, moov, the rest
 *   of the moov's reserve as `free`, mdat) or, once [Mp4MoovFirst] moved a moov that outgrew the
 *   reserve, ftyp, moov, mdat;
 * - a `free` or `skip` box, wherever it sits, holds zeros only;
 * - `moov` holds one mvhd and at least one `trak`; each `trak` holds one tkhd and one `mdia`, and
 *   each `mdia` one mdhd;
 * - the creation and modification times of every mvhd, tkhd and mdhd are zero: 32 bits each in
 *   version 0, 64 in version 1, and any other version is a rejection;
 * - no `udta`, `meta` or `uuid` (XMP) box sits anywhere. The walk descends into every container
 *   of the movie, track, media and sample tables, into `dref`, `stsd` and the audio and video
 *   sample entries; a sample entry of any other type is a rejection. Any other box is a leaf,
 *   skipped by its size;
 * - a box shorter than its header, one that runs past its parent or the file, a size of zero
 *   (to the end of the file) anywhere but the top level, a type that is not four printable
 *   characters, and nesting deeper than [MAX_DEPTH] are rejections.
 *
 * Only box headers, the times and the padding are read: the other leaves, `mdat` included, are
 * skipped by position.
 */
private class Mp4Check(private val file: RandomAccessFile) {
    private val length = file.length()
    private val buffer = ByteArray(LARGE_HEADER_SIZE)

    /** A box at [start]: its type, where its content starts, and where it ends. */
    private class Box(val type: String, val start: Long, val content: Long, val end: Long)

    fun run(): GuardResult {
        if (length == 0L) throw Mp4Refusal("truncated")
        var moov = false
        var mdat = false
        var position = 0L
        while (position < length) {
            val box = box(position, length, topLevel = true)
            if (position == 0L && box.type != "ftyp") throw Mp4Refusal("no ftyp")
            when (box.type) {
                "moov" -> {
                    if (moov) throw Mp4Refusal("second moov")
                    moov = true
                }
                "mdat" -> mdat = true
            }
            visit(box, depth = 0)
            position = box.end
        }
        if (!moov) throw Mp4Refusal("no moov")
        if (!mdat) throw Mp4Refusal("no mdat")
        return GuardResult.Clean
    }

    /** Checks [box] and, for a container, everything inside it. */
    private fun visit(box: Box, depth: Int) {
        if (depth > MAX_DEPTH) throw Mp4Refusal("too deep")
        if (box.type in FORBIDDEN) throw Mp4Refusal(box.type)
        when (box.type) {
            "mvhd", "tkhd", "mdhd" -> checkTimes(box)
            in PADDING -> requireZeros(box)
            "moov" -> children(box, box.content, depth).let { counts ->
                requireOne(counts, "mvhd")
                if (counts["trak"] == null) throw Mp4Refusal("no track")
            }
            "trak" -> children(box, box.content, depth).let { counts ->
                requireOne(counts, "tkhd")
                // An mdia that is missing has no mdhd either
                if (counts["mdia"] == null) throw Mp4Refusal("no mdhd")
                requireOne(counts, "mdia")
            }
            "mdia" -> requireOne(children(box, box.content, depth), "mdhd")
            "dref" -> children(box, box.content + FULL_BOX_AND_COUNT, depth)
            "stsd" -> sampleEntries(box, depth)
            in CONTAINERS -> children(box, box.content, depth)
        }
    }

    /** Each box from [from] to the end of [parent], visited; how many of each type there were. */
    private fun children(parent: Box, from: Long, depth: Int): Map<String, Int> {
        if (from > parent.end) throw Mp4Refusal("malformed box")
        val counts = HashMap<String, Int>()
        var position = from
        while (position < parent.end) {
            val child = box(position, parent.end, topLevel = false)
            counts[child.type] = (counts[child.type] ?: 0) + 1
            visit(child, depth + 1)
            position = child.end
        }
        return counts
    }

    /** The sample entries of an `stsd`: each one an audio or a video entry, whose own boxes follow its fixed fields. */
    private fun sampleEntries(stsd: Box, depth: Int) {
        if (stsd.content + FULL_BOX_AND_COUNT > stsd.end) throw Mp4Refusal("malformed box")
        var position = stsd.content + FULL_BOX_AND_COUNT
        while (position < stsd.end) {
            val entry = box(position, stsd.end, topLevel = false)
            if (entry.type in FORBIDDEN) throw Mp4Refusal(entry.type)
            val fields = when (entry.type) {
                in AUDIO_SAMPLE_ENTRIES -> {
                    // Version 0 of the sound description; versions 1 and 2 add fields of their own
                    if (entry.content + AUDIO_SAMPLE_ENTRY_FIELDS > entry.end || readUnsigned(entry.content + AUDIO_VERSION_OFFSET, 2) != 0L) throw Mp4Refusal("sample entry")
                    AUDIO_SAMPLE_ENTRY_FIELDS
                }
                in VISUAL_SAMPLE_ENTRIES -> VISUAL_SAMPLE_ENTRY_FIELDS
                else -> throw Mp4Refusal("sample entry")
            }
            children(entry, entry.content + fields, depth + 1)
            position = entry.end
        }
    }

    private fun requireOne(counts: Map<String, Int>, type: String) {
        when (counts[type]) {
            null -> throw Mp4Refusal("no $type")
            1 -> Unit
            else -> throw Mp4Refusal("second $type")
        }
    }

    /** mvhd, tkhd and mdhd start alike: version, flags, then the creation and the modification time. */
    private fun checkTimes(box: Box) {
        if (box.content + FULL_BOX_FIELDS > box.end) throw Mp4Refusal("malformed box")
        val width = when (readUnsigned(box.content, 1).toInt()) {
            0 -> 4
            1 -> 8
            else -> throw Mp4Refusal("${box.type} version")
        }
        if (box.content + FULL_BOX_FIELDS + 2L * width > box.end) throw Mp4Refusal("malformed box")
        val creation = readUnsigned(box.content + FULL_BOX_FIELDS, width)
        val modification = readUnsigned(box.content + FULL_BOX_FIELDS + width, width)
        if (creation != 0L || modification != 0L) throw Mp4Refusal("${box.type} time")
    }

    /**
     * A `free` or `skip` box holds zeros only: the space the streamable layout keeps for the moov
     * comes zeroed, so anything in it, an earlier moov with the clock in it included, is a rejection.
     */
    private fun requireZeros(box: Box) {
        val chunk = ByteArray(ZERO_CHECK_CHUNK)
        var position = box.content
        while (position < box.end) {
            val count = minOf(chunk.size.toLong(), box.end - position).toInt()
            file.seek(position)
            file.readFully(chunk, 0, count)
            for (index in 0 until count) if (chunk[index].toInt() != 0) throw Mp4Refusal(box.type)
            position += count
        }
    }

    /**
     * The box header at [position], whose box must end by [limit]: a 32-bit size and the type, then
     * a 64-bit size when the first is 1. A size of 0 runs to [limit], at the top level only.
     */
    private fun box(position: Long, limit: Long, topLevel: Boolean): Box {
        if (limit - position < HEADER_SIZE) throw overrun(limit)
        read(position, HEADER_SIZE)
        val type = String(buffer, 4, 4, Charsets.ISO_8859_1)
        if ((4 until HEADER_SIZE).any { !isTypeCharacter(buffer[it]) }) throw Mp4Refusal("malformed box")
        val (size, headerSize) = when (val size32 = unsigned(0, 4)) {
            LARGE_SIZE -> {
                if (limit - position < LARGE_HEADER_SIZE) throw overrun(limit)
                read(position + HEADER_SIZE, LARGE_HEADER_SIZE - HEADER_SIZE)
                unsigned(0, 8) to LARGE_HEADER_SIZE
            }
            TO_THE_END -> if (topLevel) (limit - position) to HEADER_SIZE else throw Mp4Refusal("malformed box")
            else -> size32 to HEADER_SIZE
        }
        // A 64-bit size past Long.MAX_VALUE reads as negative
        if (size < headerSize) throw Mp4Refusal("malformed box")
        if (size > limit - position) throw overrun(limit)
        return Box(type, position, position + headerSize, position + size)
    }

    /** A box that runs past [limit]: past the end of the file, or past its parent's. */
    private fun overrun(limit: Long) = Mp4Refusal(if (limit == length) "truncated" else "malformed box")

    private fun read(position: Long, count: Int) {
        file.seek(position)
        file.readFully(buffer, 0, count)
    }

    /** [width] big-endian bytes at [position] of the file. */
    private fun readUnsigned(position: Long, width: Int): Long {
        read(position, width)
        return unsigned(0, width)
    }

    /** [width] big-endian bytes of [buffer] from [offset]. */
    private fun unsigned(offset: Int, width: Int): Long {
        var value = 0L
        for (index in offset until offset + width) value = (value shl 8) or (buffer[index].toLong() and 0xFF)
        return value
    }

    /** Printable ASCII, and the © that QuickTime's own tags start with. */
    private fun isTypeCharacter(byte: Byte): Boolean = (byte.toInt() and 0xFF).let { it in 0x20..0x7E || it == 0xA9 }

    private companion object {
        const val HEADER_SIZE = 8
        const val LARGE_HEADER_SIZE = 16
        const val LARGE_SIZE = 1L
        const val TO_THE_END = 0L

        /** A full box's version and flags. */
        const val FULL_BOX_FIELDS = 4

        /** A full box's version and flags, then a 32-bit entry count: `dref` and `stsd`. */
        const val FULL_BOX_AND_COUNT = 8

        /** The sample entry's 8 bytes, then version 0 of the audio fields (ISO/IEC 14496-12 §12.2.3). */
        const val AUDIO_SAMPLE_ENTRY_FIELDS = 28

        /** Where the sound description's version sits, after the sample entry's 8 bytes. */
        const val AUDIO_VERSION_OFFSET = 8L

        /** The sample entry's 8 bytes, then the visual fields (ISO/IEC 14496-12 §12.1.3). */
        const val VISUAL_SAMPLE_ENTRY_FIELDS = 78

        const val MAX_DEPTH = 16

        /** User data, metadata, and the extended-type box Media3 writes XMP into. */
        val FORBIDDEN = setOf("udta", "meta", "uuid")

        /** Space that holds nothing; [requireZeros] reads it in pieces of [ZERO_CHECK_CHUNK]. */
        val PADDING = setOf("free", "skip")

        const val ZERO_CHECK_CHUNK = 16 * 1024

        /** Containers whose children follow their header at once. */
        val CONTAINERS = setOf("minf", "dinf", "stbl", "edts", "mvex", "moof", "traf", "mfra", "tref")

        /** AAC, which voice notes and video carry. */
        val AUDIO_SAMPLE_ENTRIES = setOf("mp4a")

        /** H.264, which video is transcoded to, and the other codecs Media3's muxer writes into MP4. */
        val VISUAL_SAMPLE_ENTRIES = setOf("avc1", "avc3", "hvc1", "hev1", "av01", "vp09", "mp4v")
    }
}

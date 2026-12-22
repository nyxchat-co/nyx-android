package com.nyx.nyxchat.data.attachments.crypto

import com.nyx.nyxchat.domain.attachment.AnimatedImageTypes
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind

/** What the first bytes of a decrypted attachment are, whatever the descriptor claims. */
enum class SniffedType(val mediaType: String) {
    JPEG("image/jpeg"),
    PNG("image/png"),
    GIF("image/gif"),
    WEBP("image/webp"),

    /** HEIF, HEIC included: writers lead with either brand, so the brand does not tell them apart. */
    HEIF("image/heif"),
    AVIF("image/avif"),

    /**
     * An ISO base media file with an MP4 brand. Nyx's own video and voice notes are these, and so
     * is audio-only MP4 from writers that lead with `mp42` or `isom`.
     */
    MP4("video/mp4"),

    /** An MP4 whose brand says audio only (`M4A `, `M4B `). */
    M4A("audio/mp4"),
    QUICKTIME("video/quicktime"),
    PDF("application/pdf"),

    /** A ZIP archive that none of the container types below describes. */
    ZIP("application/zip"),

    /** OOXML documents: an OPC package whose parts sit under `word/`, `xl/` or `ppt/`. */
    DOCX("application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
    XLSX("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
    PPTX("application/vnd.openxmlformats-officedocument.presentationml.presentation"),

    /**
     * An OPC package whose head names no `word/`, `xl/` or `ppt/` part. Its media type is the
     * prefix the three OOXML document types share, not a registered type.
     */
    OOXML("application/vnd.openxmlformats-officedocument"),

    /**
     * ODF documents and EPUB books, which name their type in a stored first entry `mimetype`, in
     * an archive with nothing of an app.
     */
    ODT("application/vnd.oasis.opendocument.text"),
    ODS("application/vnd.oasis.opendocument.spreadsheet"),
    ODP("application/vnd.oasis.opendocument.presentation"),
    ODG("application/vnd.oasis.opendocument.graphics"),
    EPUB("application/epub+zip"),

    /** An Android app: an `AndroidManifest.xml` or `classes*.dex` entry, whatever else is there. */
    APK("application/vnd.android.package-archive"),

    /**
     * A Java archive: a `META-INF/` entry, nothing of an app, and no first entry `mimetype`, behind
     * which ODF and EPUB keep their manifest in `META-INF/`.
     */
    JAR("application/java-archive"),
    HTML("text/html"),
    SVG("image/svg+xml"),
    XML("application/xml"),
    TEXT("text/plain"),

    /** Nothing recognisable. It confirms no claim. */
    UNKNOWN("application/octet-stream"),
}

/** The frame header of a JPEG: its size, and whether it is baseline (SOF0). */
data class JpegFrame(val width: Int, val height: Int, val baseline: Boolean)

/**
 * Sniffs decrypted attachment bytes before anything renders them (`docs/protocols/attachments.md`, "On the device").
 *
 * The descriptor's `media_type` is only a claim. What may render inline is decided here, by
 * the bytes, against an explicit allowlist: JPEG and PNG for images, MP4 for video and voice.
 * WebP, GIF, HEIF and AVIF are never decoded from a peer, and SVG and HTML are never images,
 * even though SVG's media type starts with `image/`. An item whose bytes do not fit its kind is
 * shown as a file ("Content doesn't match its type").
 *
 * A ZIP container is an app, an ODF document or an EPUB, a Java archive or an Office document by
 * the entry names in its local file headers, read without inflating anything; any other is a ZIP.
 *
 * Everything here reads at most [HEAD_SIZE] bytes and allocates nothing in proportion to them.
 */
object MediaSniffer {

    /** How many decrypted bytes the sniffer looks at. */
    const val HEAD_SIZE = 4_096

    private val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

    private val MP4_BRANDS = setOf("isom", "iso2", "iso3", "iso4", "iso5", "iso6", "mp41", "mp42", "avc1", "M4V ", "dash")
    private val M4A_BRANDS = setOf("M4A ", "M4B ")
    private val HEIF_BRANDS = setOf("heic", "heix", "hevc", "hevx", "heim", "heis", "hevm", "hevs", "mif1", "msf1")
    private val AVIF_BRANDS = setOf("avif", "avis")
    private const val QUICKTIME_BRAND = "qt  "

    /**
     * Tags that make a document HTML when one opens it, after leading whitespace (the WHATWG
     * MIME Sniffing "HTML" patterns). Each must be followed by a space or `>`.
     */
    private val HTML_TAGS = listOf(
        "<!DOCTYPE HTML", "<HTML", "<HEAD", "<SCRIPT", "<IFRAME", "<H1", "<DIV", "<FONT", "<TABLE", "<A", "<STYLE",
        "<TITLE", "<B", "<BODY", "<BR", "<P", "<!--",
    )

    /** What [head] is, from its first [length] bytes. */
    fun sniff(head: ByteArray, length: Int = head.size): SniffedType {
        val size = minOf(length, head.size, HEAD_SIZE)
        if (size <= 0) return SniffedType.UNKNOWN
        val bytes = if (size == head.size) head else head.copyOf(size)

        binaryType(bytes)?.let { return it }

        // UTF-16 and UTF-32 text is not guessed at: nothing in Nyx needs it, and HTML hides well there.
        if (bytes.startsWith(0xFE, 0xFF) || bytes.startsWith(0xFF, 0xFE)) return SniffedType.UNKNOWN

        markupType(bytes)?.let { return it }

        return if (bytes.none { isBinaryByte(it.toInt() and 0xFF) }) SniffedType.TEXT else SniffedType.UNKNOWN
    }

    /**
     * Whether bytes sniffed as [sniffed] may be shown inline as [kind] while claiming
     * [claimedMediaType]: an `image` only as JPEG or PNG and exactly as claimed, or as the GIF, WebP
     * or PNG that one of the animated types names ([AnimatedImageTypes]), a `video` only
     * as MP4, a `voice` note only as MP4 or M4A. A `file` is a file whatever it holds.
     */
    fun fitsKind(kind: AttachmentKind, claimedMediaType: String, sniffed: SniffedType): Boolean = when (kind) {
        AttachmentKind.IMAGE -> ((sniffed == SniffedType.JPEG || sniffed == SniffedType.PNG) && claimedMediaType == sniffed.mediaType) ||
            AnimatedImageTypes.sniffedTypeOf(claimedMediaType) == sniffed.mediaType
        AttachmentKind.VIDEO -> sniffed == SniffedType.MP4 && claimedMediaType == SniffedType.MP4.mediaType
        AttachmentKind.VOICE -> (sniffed == SniffedType.MP4 || sniffed == SniffedType.M4A) && claimedMediaType == SniffedType.M4A.mediaType
        AttachmentKind.FILE -> true
    }

    /**
     * Whether the bytes are what [claimedMediaType] says. A file whose bytes differ from its claim
     * is never handed to another app. A match is only one condition for that: the attachments protocol
     * allowlist of claimed types is the other, and it is what keeps apps, archives and markup
     * from other apps, because ZIP containers are told apart by entry names the sender chose.
     *
     * - [SniffedType.UNKNOWN] confirms nothing.
     * - [SniffedType.OOXML] confirms any of the three OOXML document types; [SniffedType.DOCX],
     *   [SniffedType.XLSX] and [SniffedType.PPTX] confirm only their own. None of them confirms a
     *   macro-enabled or template type, which the head cannot tell from a document.
     * - [SniffedType.HEIF] confirms `image/heic` too, and [SniffedType.MP4] confirms `audio/mp4`
     *   too, because their brands do not separate the two.
     */
    fun matchesClaim(claimedMediaType: String, sniffed: SniffedType): Boolean = when (sniffed) {
        SniffedType.UNKNOWN -> false
        SniffedType.OOXML -> claimedMediaType in OOXML_DOCUMENT_TYPES
        SniffedType.HEIF -> claimedMediaType == sniffed.mediaType || claimedMediaType == HEIC_MEDIA_TYPE
        SniffedType.MP4 -> claimedMediaType == sniffed.mediaType || claimedMediaType == SniffedType.M4A.mediaType
        else -> claimedMediaType == sniffed.mediaType
    }

    private const val HEIC_MEDIA_TYPE = "image/heic"

    private val OOXML_DOCUMENT_TYPES = setOf(SniffedType.DOCX.mediaType, SniffedType.XLSX.mediaType, SniffedType.PPTX.mediaType)

    /**
     * The frame header of the JPEG in [bytes], found by walking its marker segments from SOI to
     * the first SOF marker. Null when [bytes] is not a JPEG, ends first, reaches a scan or EOI
     * before any frame, or carries a malformed segment length.
     *
     * Only headers are read: this decodes no pixel, so it is safe on peer bytes in this process.
     */
    fun jpegFrame(bytes: ByteArray): JpegFrame? {
        if (bytes.size < 4 || !bytes.startsWith(0xFF, 0xD8)) return null
        var position = 2
        while (position < bytes.size) {
            if (bytes.unsigned(position) != 0xFF) return null
            // A marker may be preceded by any number of 0xFF fill bytes.
            while (position < bytes.size && bytes.unsigned(position) == 0xFF) position++
            if (position >= bytes.size) return null
            val marker = bytes.unsigned(position++)
            when (marker) {
                // Markers without a length: TEM and the restart markers.
                0x01, in 0xD0..0xD7 -> continue
                // A second SOI, EOI or the start of a scan, all before any frame.
                0xD8, 0xD9, 0xDA -> return null
            }
            if (position + 2 > bytes.size) return null
            val length = bytes.unsignedShort(position)
            if (length < 2 || position + length > bytes.size) return null
            if (isStartOfFrame(marker)) {
                if (length < SOF_MINIMUM_LENGTH) return null
                return JpegFrame(
                    width = bytes.unsignedShort(position + 5),
                    height = bytes.unsignedShort(position + 3),
                    baseline = marker == 0xC0,
                )
            }
            position += length
        }
        return null
    }

    /** SOF segment: length (2), precision (1), height (2), width (2), component count (1). */
    private const val SOF_MINIMUM_LENGTH = 8

    /** SOF0–SOF15, except DHT (C4), JPG (C8) and DAC (CC), which share the range. */
    private fun isStartOfFrame(marker: Int): Boolean = marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC

    private fun binaryType(bytes: ByteArray): SniffedType? = when {
        bytes.startsWith(0xFF, 0xD8, 0xFF) -> SniffedType.JPEG
        bytes.size >= PNG_SIGNATURE.size && bytes.copyOf(PNG_SIGNATURE.size).contentEquals(PNG_SIGNATURE) -> SniffedType.PNG
        bytes.startsAscii("GIF87a") || bytes.startsAscii("GIF89a") -> SniffedType.GIF
        bytes.startsAscii("RIFF") && bytes.asciiAt(8, 4) == "WEBP" -> SniffedType.WEBP
        bytes.asciiAt(4, 4) == "ftyp" -> isoBrandType(bytes.asciiAt(8, 4))
        bytes.startsAscii("%PDF-") -> SniffedType.PDF
        bytes.isZipLocalHeader(0) -> zipType(bytes)
        bytes.startsWith(0x50, 0x4B, 0x05, 0x06) -> SniffedType.ZIP
        else -> null
    }

    /** The fixed part of a ZIP local file header (APPNOTE 4.3.7) and the fields read from it. */
    private const val ZIP_HEADER_SIZE = 30
    private const val ZIP_FLAGS = 6
    private const val ZIP_METHOD = 8
    private const val ZIP_COMPRESSED_SIZE = 18
    private const val ZIP_NAME_LENGTH = 26
    private const val ZIP_EXTRA_LENGTH = 28

    /** General-purpose bit 3: the sizes follow the data, and the header holds zeros. */
    private const val ZIP_DATA_DESCRIPTOR = 0x0008
    private const val ZIP_STORED = 0

    /** A size that is really in the ZIP64 extra field. */
    private const val ZIP64_SIZE = 0xFFFF_FFFFL

    private const val MIMETYPE_ENTRY = "mimetype"

    private val MIMETYPE_TYPES = listOf(SniffedType.ODT, SniffedType.ODS, SniffedType.ODP, SniffedType.ODG, SniffedType.EPUB)

    /** OPC package entries (ECMA-376 Part 2) other than the document parts. */
    private const val CONTENT_TYPES_ENTRY = "[Content_Types].xml"
    private val OPC_FOLDERS = listOf("_rels/", "docProps/", "customXml/")

    private const val SEEN_APP = 1
    private const val SEEN_JAVA = 2
    private const val SEEN_OPC = 4
    private const val SEEN_WORD = 8
    private const val SEEN_SHEET = 16
    private const val SEEN_SLIDES = 32
    private const val SEEN_PARTS = SEEN_WORD or SEEN_SHEET or SEEN_SLIDES

    /**
     * A ZIP archive by the local file headers in its head. Nothing is inflated.
     *
     * - An app's entries make it [SniffedType.APK], whatever else is there.
     * - Otherwise a first entry named `mimetype` makes it an ODF-style container: the document
     *   that entry names when it is stored and holds exactly one of [MIMETYPE_TYPES], and
     *   [SniffedType.ZIP] when it is deflated, names anything else or is cut off. Its `META-INF/`,
     *   where ODF and EPUB keep their manifest, and any OPC entry count for nothing.
     * - Otherwise a `META-INF/` entry makes it [SniffedType.JAR]. OPC entries make it OOXML,
     *   narrowed by its part folder when exactly one of `word/`, `xl/` and `ppt/` appears.
     * - Anything else, part folders that disagree included, is [SniffedType.ZIP].
     *
     * The sender chooses the entry names and their order, so this tells honest files apart and is
     * no defence: an APK can put `[Content_Types].xml` or `mimetype` first and its own entries
     * past the head.
     */
    private fun zipType(bytes: ByteArray): SniffedType {
        val seen = zipEntriesSeen(bytes)
        return when {
            seen and SEEN_APP != 0 -> SniffedType.APK
            bytes.zipEntryNameIs(0, MIMETYPE_ENTRY) -> mimetypeEntryType(bytes)
            else -> containerType(seen)
        }
    }

    /**
     * What the entry names in the head show, as `SEEN_` bits.
     *
     * The walk follows each entry's compressed size, and scans for the next header when the size
     * is in a data descriptor or ZIP64 field. It stops at a header that does not fit the head.
     */
    private fun zipEntriesSeen(bytes: ByteArray): Int {
        var seen = 0
        var offset = 0
        while (offset <= bytes.size - ZIP_HEADER_SIZE && bytes.isZipLocalHeader(offset)) {
            val nameStart = offset + ZIP_HEADER_SIZE
            val nameLength = bytes.littleEndianShort(offset + ZIP_NAME_LENGTH)
            if (nameStart + nameLength > bytes.size) break
            seen = seen or entrySeen(bytes, nameStart, nameLength)

            val dataStart = nameStart + nameLength + bytes.littleEndianShort(offset + ZIP_EXTRA_LENGTH)
            val compressedSize = bytes.littleEndianInt(offset + ZIP_COMPRESSED_SIZE)
            val sizeKnown = bytes.littleEndianShort(offset + ZIP_FLAGS) and ZIP_DATA_DESCRIPTOR == 0 && compressedSize != ZIP64_SIZE
            offset = if (sizeKnown) minOf(dataStart + compressedSize, bytes.size.toLong()).toInt() else nextZipLocalHeader(bytes, dataStart)
        }
        return seen
    }

    /** The type the stored first entry `mimetype` names, or [SniffedType.ZIP]. */
    private fun mimetypeEntryType(bytes: ByteArray): SniffedType {
        if (bytes.littleEndianShort(ZIP_METHOD) != ZIP_STORED) return SniffedType.ZIP
        val start = ZIP_HEADER_SIZE + MIMETYPE_ENTRY.length + bytes.littleEndianShort(ZIP_EXTRA_LENGTH)
        val length = bytes.littleEndianInt(ZIP_COMPRESSED_SIZE)
        return MIMETYPE_TYPES.firstOrNull { length == it.mediaType.length.toLong() && bytes.regionIsAscii(start, it.mediaType) } ?: SniffedType.ZIP
    }

    private fun entrySeen(bytes: ByteArray, start: Int, length: Int): Int = when {
        bytes.nameIs(start, length, "AndroidManifest.xml") || bytes.isDexName(start, length) -> SEEN_APP
        bytes.nameStartsWith(start, length, "META-INF/") -> SEEN_JAVA
        bytes.nameIs(start, length, CONTENT_TYPES_ENTRY) || OPC_FOLDERS.any { bytes.nameStartsWith(start, length, it) } -> SEEN_OPC
        bytes.nameStartsWith(start, length, "word/") -> SEEN_WORD
        bytes.nameStartsWith(start, length, "xl/") -> SEEN_SHEET
        bytes.nameStartsWith(start, length, "ppt/") -> SEEN_SLIDES
        else -> 0
    }

    /** A container with nothing of an app and no first entry `mimetype`, by the entries [seen]. */
    private fun containerType(seen: Int): SniffedType = when {
        seen and SEEN_JAVA != 0 -> SniffedType.JAR
        seen and SEEN_OPC == 0 -> SniffedType.ZIP
        else -> when (seen and SEEN_PARTS) {
            0 -> SniffedType.OOXML
            SEEN_WORD -> SniffedType.DOCX
            SEEN_SHEET -> SniffedType.XLSX
            SEEN_SLIDES -> SniffedType.PPTX
            else -> SniffedType.ZIP
        }
    }

    /** The offset of the next local file header at or after [from], or the end of [bytes]. */
    private fun nextZipLocalHeader(bytes: ByteArray, from: Int): Int {
        var index = from
        while (index <= bytes.size - 4) {
            if (bytes.isZipLocalHeader(index)) return index
            index++
        }
        return bytes.size
    }

    /** `classes.dex`, `classes2.dex` and so on, at the root. */
    private fun ByteArray.isDexName(start: Int, length: Int): Boolean {
        val digits = length - "classes".length - ".dex".length
        if (digits < 0 || !nameStartsWith(start, length, "classes") || !regionIsAscii(start + length - ".dex".length, ".dex")) return false
        return (0 until digits).all { unsigned(start + "classes".length + it) in '0'.code..'9'.code }
    }

    private fun ByteArray.isZipLocalHeader(index: Int): Boolean = index + 4 <= size && unsigned(index) == 0x50 && unsigned(index + 1) == 0x4B && unsigned(index + 2) == 0x03 && unsigned(index + 3) == 0x04

    /** Whether the local file header at [offset] fits in this head and names [name]. */
    private fun ByteArray.zipEntryNameIs(offset: Int, name: String): Boolean = offset + ZIP_HEADER_SIZE <= size && nameIs(offset + ZIP_HEADER_SIZE, littleEndianShort(offset + ZIP_NAME_LENGTH), name)

    private fun ByteArray.nameIs(start: Int, length: Int, name: String): Boolean = length == name.length && regionIsAscii(start, name)

    private fun ByteArray.nameStartsWith(start: Int, length: Int, prefix: String): Boolean = length >= prefix.length && regionIsAscii(start, prefix)

    private fun ByteArray.regionIsAscii(start: Int, text: String): Boolean = start >= 0 && start + text.length <= size && text.indices.all { this[start + it] == text[it].code.toByte() }

    private fun ByteArray.littleEndianShort(index: Int): Int = unsigned(index) or (unsigned(index + 1) shl 8)

    private fun ByteArray.littleEndianInt(index: Int): Long = littleEndianShort(index).toLong() or (littleEndianShort(index + 2).toLong() shl 16)

    /** An ISO base media file by its major brand; an unknown brand is [SniffedType.UNKNOWN]. */
    private fun isoBrandType(brand: String?): SniffedType = when (brand) {
        in MP4_BRANDS -> SniffedType.MP4
        in M4A_BRANDS -> SniffedType.M4A
        in HEIF_BRANDS -> SniffedType.HEIF
        in AVIF_BRANDS -> SniffedType.AVIF
        QUICKTIME_BRAND -> SniffedType.QUICKTIME
        else -> SniffedType.UNKNOWN
    }

    /** HTML, SVG or other XML, read case-insensitively after a UTF-8 BOM and whitespace. */
    private fun markupType(bytes: ByteArray): SniffedType? {
        var start = if (bytes.startsWith(0xEF, 0xBB, 0xBF)) 3 else 0
        while (start < bytes.size && isWhitespaceByte(bytes.unsigned(start))) start++
        if (start >= bytes.size || bytes[start] != '<'.code.toByte()) return null
        val text = String(bytes, start, bytes.size - start, Charsets.ISO_8859_1).uppercase(java.util.Locale.ROOT)

        if (text.startsWith("<SVG") && text.isTagEnd("<SVG".length)) return SniffedType.SVG
        if (text.startsWith("<!DOCTYPE SVG")) return SniffedType.SVG
        HTML_TAGS.forEach { tag -> if (text.startsWith(tag) && text.isTagEnd(tag.length)) return SniffedType.HTML }
        if (text.startsWith("<?XML")) return if (SVG_ROOT.containsMatchIn(text)) SniffedType.SVG else SniffedType.XML
        return null
    }

    /** An `<svg` element anywhere in an XML document's head. */
    private val SVG_ROOT = Regex("<SVG[\\s>/]")

    private fun String.isTagEnd(index: Int): Boolean = index < length && (this[index] == ' ' || this[index] == '>' || this[index] == '\t' || this[index] == '\n' || this[index] == '\r' || this[index] == '/')

    /** WHATWG MIME Sniffing "binary data bytes": controls that plain text never holds. */
    private fun isBinaryByte(value: Int): Boolean = value in 0x00..0x08 || value == 0x0B || value in 0x0E..0x1A || value in 0x1C..0x1F

    private fun isWhitespaceByte(value: Int): Boolean = value == 0x09 || value == 0x0A || value == 0x0C || value == 0x0D || value == 0x20

    private fun ByteArray.unsigned(index: Int): Int = this[index].toInt() and 0xFF

    private fun ByteArray.unsignedShort(index: Int): Int = (unsigned(index) shl 8) or unsigned(index + 1)

    private fun ByteArray.startsWith(vararg values: Int): Boolean = size >= values.size && values.indices.all { unsigned(it) == values[it] }

    private fun ByteArray.startsAscii(prefix: String): Boolean = asciiAt(0, prefix.length) == prefix

    private fun ByteArray.asciiAt(offset: Int, length: Int): String? = if (size >= offset + length) String(this, offset, length, Charsets.ISO_8859_1) else null
}

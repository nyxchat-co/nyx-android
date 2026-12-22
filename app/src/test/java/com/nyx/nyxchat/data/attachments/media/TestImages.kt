package com.nyx.nyxchat.data.attachments.media

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32

/**
 * Images built in the tests: real JPEG and PNG from `Bitmap.compress`, and the metadata a camera or
 * an editor adds to them, written byte by byte so each test knows exactly what the source carries.
 */
internal object TestImages {

    /** EXIF orientation 6: the stored image is shown turned 90° clockwise. */
    const val ORIENTATION_ROTATE_90 = 6

    const val USER_COMMENT = "Taken at home"

    private const val PNG_SIGNATURE_SIZE = 8

    /** The end of a PNG's IHDR chunk: the signature, then length, type, 13 bytes of data and the CRC. */
    private const val PNG_AFTER_IHDR = 8 + 4 + 4 + 13 + 4

    fun encode(bitmap: Bitmap, format: Bitmap.CompressFormat, quality: Int = 90): ByteArray = ByteArrayOutputStream().also { bitmap.compress(format, quality, it) }.toByteArray()

    /** A [width] × [height] bitmap of [color], with [corner] in the [cornerSize] × [cornerSize] pixels at the top left. */
    fun cornered(width: Int, height: Int, color: Int, corner: Int, cornerSize: Int = 16): Bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
        eraseColor(color)
        setPixels(IntArray(cornerSize * cornerSize) { corner }, 0, cornerSize, 0, 0, cornerSize, cornerSize)
    }

    /** A [width] × [height] opaque bitmap whose colour runs smoothly from corner to corner, as a photo's sky does. */
    fun gradient(width: Int, height: Int): Bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
        val row = IntArray(width)
        for (y in 0 until height) {
            for (x in 0 until width) row[x] = (0xFF shl 24) or ((x * 255 / width) shl 16) or ((y * 255 / height) shl 8) or 0x80
            setPixels(row, 0, width, 0, y, width, 1)
        }
    }

    /** A [width] × [height] opaque bitmap of random pixels, which no JPEG compresses well. */
    fun noise(width: Int, height: Int, seed: Int = 1): Bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
        val random = java.util.Random(seed.toLong())
        setPixels(IntArray(width * height) { (0xFF shl 24) or random.nextInt(0x1000000) }, 0, width, 0, 0, width, height)
    }

    /** A JPEG of [bitmap] carrying what a camera adds: an Exif APP1 with [orientation], GPS, a comment and a thumbnail, an XMP APP1 and a COM segment. */
    fun cameraJpeg(bitmap: Bitmap, orientation: Int): ByteArray {
        val thumbnail = encode(cornered(32, 24, android.graphics.Color.GREEN, android.graphics.Color.RED, cornerSize = 4), Bitmap.CompressFormat.JPEG, 50)
        val xmp = segment(0xE1, "http://ns.adobe.com/xap/1.0/\u0000<x:xmpmeta><rdf:Description exif:GPSLatitude=\"44,49N\"/></x:xmpmeta>".toByteArray())
        val comment = segment(0xFE, USER_COMMENT.toByteArray())
        val jpeg = encode(bitmap, Bitmap.CompressFormat.JPEG, 95)
        return withSegmentAfterSoi(jpeg, exifSegment(orientation, thumbnail) + xmp + comment)
    }

    /** [jpeg] with [segment], a whole marker segment, right after SOI. */
    fun withSegmentAfterSoi(jpeg: ByteArray, segment: ByteArray): ByteArray = jpeg.copyOfRange(0, 2) + segment + jpeg.copyOfRange(2, jpeg.size)

    /** A JPEG marker segment: `FF`, [marker], the length, [payload]. */
    fun segment(marker: Int, payload: ByteArray): ByteArray {
        val length = payload.size + 2
        return byteArrayOf(0xFF.toByte(), marker.toByte(), (length shr 8).toByte(), length.toByte()) + payload
    }

    /**
     * An APP1 Exif segment as a camera writes one: IFD0 with [orientation], an Exif IFD with a
     * user comment, a GPS IFD with a latitude and a longitude, and IFD1 naming [thumbnail], an
     * embedded JPEG. Big-endian TIFF.
     */
    fun exifSegment(orientation: Int, thumbnail: ByteArray, userComment: String = USER_COMMENT): ByteArray {
        val comment = "ASCII\u0000\u0000\u0000".toByteArray(Charsets.US_ASCII) + userComment.toByteArray(Charsets.US_ASCII)
        val ifd0At = 8
        val exifAt = ifd0At + ifdSize(3)
        val gpsAt = exifAt + ifdSize(1)
        val ifd1At = gpsAt + ifdSize(5)
        val commentAt = ifd1At + ifdSize(3)
        val latitudeAt = commentAt + comment.size + comment.size % 2
        val longitudeAt = latitudeAt + 24
        val thumbnailAt = longitudeAt + 24

        val tiff = ByteArrayOutputStream()
        DataOutputStream(tiff).apply {
            // "MM", 42, the offset of IFD0
            writeBytes("MM")
            writeShort(42)
            writeInt(ifd0At)

            // IFD0: orientation, the Exif IFD, the GPS IFD; then IFD1
            writeShort(3)
            entry(0x0112, TYPE_SHORT, 1, inlineShort(orientation))
            entry(0x8769, TYPE_LONG, 1, exifAt)
            entry(0x8825, TYPE_LONG, 1, gpsAt)
            writeInt(ifd1At)

            // Exif IFD: the user comment
            writeShort(1)
            entry(0x9286, TYPE_UNDEFINED, comment.size, commentAt)
            writeInt(0)

            // GPS IFD: version, N 44° 49', E 20° 27'
            writeShort(5)
            entry(0x0000, TYPE_BYTE, 4, 0x02030000)
            entry(0x0001, TYPE_ASCII, 2, 'N'.code shl 24)
            entry(0x0002, TYPE_RATIONAL, 3, latitudeAt)
            entry(0x0003, TYPE_ASCII, 2, 'E'.code shl 24)
            entry(0x0004, TYPE_RATIONAL, 3, longitudeAt)
            writeInt(0)

            // IFD1: a JPEG thumbnail
            writeShort(3)
            entry(0x0103, TYPE_SHORT, 1, inlineShort(6))
            entry(0x0201, TYPE_LONG, 1, thumbnailAt)
            entry(0x0202, TYPE_LONG, 1, thumbnail.size)
            writeInt(0)

            write(comment)
            if (comment.size % 2 != 0) writeByte(0)
            rationals(44, 49, 0)
            rationals(20, 27, 0)
            write(thumbnail)
            flush()
        }
        return segment(0xE1, "Exif\u0000\u0000".toByteArray(Charsets.US_ASCII) + tiff.toByteArray())
    }

    /** [png] with a chunk of [type] and [data] right after IHDR. */
    fun withChunkAfterIhdr(png: ByteArray, type: String, data: ByteArray): ByteArray = png.copyOfRange(0, PNG_AFTER_IHDR) + chunk(type, data) + png.copyOfRange(PNG_AFTER_IHDR, png.size)

    /** A PNG chunk with its CRC. */
    fun chunk(type: String, data: ByteArray): ByteArray {
        val typeBytes = type.toByteArray(Charsets.US_ASCII)
        val crc = CRC32().apply {
            update(typeBytes)
            update(data)
        }
        return ByteBuffer.allocate(12 + data.size).putInt(data.size).put(typeBytes).put(data).putInt(crc.value.toInt()).array()
    }

    /** The chunk types of [png], in order. */
    fun pngChunkTypes(png: ByteArray): List<String> {
        val types = mutableListOf<String>()
        var position = PNG_SIGNATURE_SIZE
        while (position + 8 <= png.size) {
            val length = ByteBuffer.wrap(png, position, 4).int
            types += String(png, position + 4, 4, Charsets.US_ASCII)
            position += 12 + length
        }
        return types
    }

    /**
     * A GIF89a of [frames] frames, each [width] × [height] of blue with a red [cornerSize] square at
     * its top left, from a four-colour global table, with a comment extension before the first frame
     * and, when there is more than one, the NETSCAPE loop extension. Its LZW data sends a clear code
     * after every two pixels, so every code stays three bits wide.
     */
    fun gif(width: Int, height: Int, frames: Int = 1, cornerSize: Int = 4): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("GIF89a".toByteArray(Charsets.US_ASCII))
        out.write(littleEndianShort(width) + littleEndianShort(height))
        // A global table of 4 colours (packed size 1), 2 bits of colour resolution; background 0
        out.write(byteArrayOf(0x91.toByte(), 0, 0))
        // Blue, red, black, white
        out.write(byteArrayOf(0, 0, 0xFF.toByte(), 0xFF.toByte(), 0, 0, 0, 0, 0, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte()))
        out.write(byteArrayOf(0x21, 0xFE.toByte()) + subBlocks(USER_COMMENT.toByteArray(Charsets.US_ASCII)))
        if (frames > 1) out.write(byteArrayOf(0x21, 0xFF.toByte(), 0x0B) + "NETSCAPE2.0".toByteArray(Charsets.US_ASCII) + byteArrayOf(0x03, 0x01, 0, 0, 0))
        repeat(frames) {
            // A graphic control extension of 0.1 s, then the image descriptor with no local table
            out.write(byteArrayOf(0x21, 0xF9.toByte(), 0x04, 0, 10, 0, 0, 0))
            out.write(byteArrayOf(0x2C, 0, 0, 0, 0) + littleEndianShort(width) + littleEndianShort(height) + byteArrayOf(0))
            val pixels = IntArray(width * height) { index -> if (index % width < cornerSize && index / width < cornerSize) 1 else 0 }
            out.write(byteArrayOf(GIF_MIN_CODE_SIZE.toByte()) + subBlocks(gifLzw(pixels)))
        }
        out.write(0x3B)
        return out.toByteArray()
    }

    /**
     * [pixels], indices into a four-colour table, as GIF LZW codes of three bits, least significant
     * bit first: a clear code before every pair of pixels keeps the table from growing past seven
     * entries, so the width never changes, then the end code.
     */
    private fun gifLzw(pixels: IntArray): ByteArray {
        val clear = 1 shl GIF_MIN_CODE_SIZE
        val codes = mutableListOf<Int>()
        pixels.forEachIndexed { index, pixel ->
            if (index % 2 == 0) codes += clear
            codes += pixel
        }
        codes += clear + 1
        val packed = ByteArray((codes.size * 3 + 7) / 8)
        codes.forEachIndexed { index, code ->
            for (bit in 0 until 3) {
                if (code shr bit and 1 == 1) {
                    val at = index * 3 + bit
                    packed[at / 8] = (packed[at / 8].toInt() or (1 shl at % 8)).toByte()
                }
            }
        }
        return packed
    }

    /** [data] as GIF sub-blocks of at most 255 bytes each, then the zero-length terminator. */
    private fun subBlocks(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        data.toList().chunked(255).forEach { block ->
            out.write(block.size)
            out.write(block.toByteArray())
        }
        out.write(0)
        return out.toByteArray()
    }

    private const val GIF_MIN_CODE_SIZE = 2

    private fun littleEndianShort(value: Int) = byteArrayOf(value.toByte(), (value shr 8).toByte())

    private fun littleEndian24(value: Int) = byteArrayOf(value.toByte(), (value shr 8).toByte(), (value shr 16).toByte())

    /**
     * [webp], a still WebP from `Bitmap.compress`, rewritten as an extended one of [width] ×
     * [height]: a `VP8X` chunk that announces EXIF, the picture's own `VP8 ` or `VP8L` chunk, and an
     * `EXIF` chunk holding [exif], a TIFF structure. Anything else the encoder wrote is left out.
     */
    fun webpWithExif(webp: ByteArray, width: Int, height: Int, exif: ByteArray): ByteArray {
        val vp8x = ByteArray(1) { 0x08 } + ByteArray(3) + littleEndian24(width - 1) + littleEndian24(height - 1)
        return riffWebp(riffChunk("VP8X", vp8x) + webpImageChunk(webp) + riffChunk("EXIF", exif))
    }

    /**
     * An animated WebP of [width] × [height]: a `VP8X` chunk with the animation flag, an `ANIM`
     * chunk, and [frames] `ANMF` frames that each hold the picture chunk of [webp], a still WebP of
     * that size.
     */
    fun animatedWebp(webp: ByteArray, width: Int, height: Int, frames: Int = 2): ByteArray {
        val vp8x = ByteArray(1) { 0x02 } + ByteArray(3) + littleEndian24(width - 1) + littleEndian24(height - 1)
        // A white background, looping forever
        val anim = byteArrayOf(-1, -1, -1, -1, 0, 0)
        val frame = ByteArray(6) + littleEndian24(width - 1) + littleEndian24(height - 1) + littleEndian24(100) + byteArrayOf(0) + webpImageChunk(webp)
        return riffWebp(riffChunk("VP8X", vp8x) + riffChunk("ANIM", anim) + (1..frames).fold(ByteArray(0)) { all, _ -> all + riffChunk("ANMF", frame) })
    }

    /** The `VP8 ` or `VP8L` chunk of [webp], header and padding included. */
    private fun webpImageChunk(webp: ByteArray): ByteArray {
        var position = 12
        while (position + 8 <= webp.size) {
            val type = String(webp, position, 4, Charsets.US_ASCII)
            val size = ByteBuffer.wrap(webp, position + 4, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).int
            val end = position + 8 + size + size % 2
            if (type == "VP8 " || type == "VP8L") return webp.copyOfRange(position, end)
            position = end
        }
        error("No picture chunk")
    }

    private fun riffChunk(type: String, data: ByteArray): ByteArray {
        val size = ByteBuffer.allocate(4).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(data.size).array()
        return type.toByteArray(Charsets.US_ASCII) + size + data + (if (data.size % 2 == 1) byteArrayOf(0) else ByteArray(0))
    }

    private fun riffWebp(chunks: ByteArray): ByteArray {
        val size = ByteBuffer.allocate(4).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(4 + chunks.size).array()
        return "RIFF".toByteArray(Charsets.US_ASCII) + size + "WEBP".toByteArray(Charsets.US_ASCII) + chunks
    }

    /** The markers of [jpeg]'s segments up to its first scan, SOI included, as `FF xx` values. */
    fun jpegMarkersBeforeScan(jpeg: ByteArray): List<Int> {
        val markers = mutableListOf(0xD8)
        var position = 2
        while (position + 4 <= jpeg.size) {
            val marker = jpeg[position + 1].toInt() and 0xFF
            markers += marker
            if (marker == 0xDA) break
            position += 2 + (((jpeg[position + 2].toInt() and 0xFF) shl 8) or (jpeg[position + 3].toInt() and 0xFF))
        }
        return markers
    }

    private fun ifdSize(entries: Int) = 2 + 12 * entries + 4

    private fun inlineShort(value: Int) = value shl 16

    private fun DataOutputStream.entry(tag: Int, type: Int, count: Int, value: Int) {
        writeShort(tag)
        writeShort(type)
        writeInt(count)
        writeInt(value)
    }

    private fun DataOutputStream.rationals(vararg numerators: Int) {
        numerators.forEach {
            writeInt(it)
            writeInt(1)
        }
    }

    private const val TYPE_BYTE = 1
    private const val TYPE_ASCII = 2
    private const val TYPE_SHORT = 3
    private const val TYPE_LONG = 4
    private const val TYPE_RATIONAL = 5
    private const val TYPE_UNDEFINED = 7
}

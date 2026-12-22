package com.nyx.nyxchat.data.attachments.media

import com.nyx.nyxchat.data.attachments.crypto.MediaSniffer
import com.nyx.nyxchat.data.attachments.crypto.SniffedType
import com.nyx.nyxchat.domain.attachment.AnimatedImageTypes
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** An animated image as it is sent: [bytes] rewritten without metadata, its [mediaType] and canvas size. */
internal class SanitizedAnimation(val bytes: ByteArray, val mediaType: String, val width: Int, val height: Int) {
    /** Zeroes [bytes] in place. */
    fun wipe() = bytes.fill(0)
}

/** A buffer whose own array is zeroed once its bytes are taken. */
private class Scratch(capacity: Int) : ByteArrayOutputStream(capacity) {
    fun take(): ByteArray = toByteArray().also { buf.fill(0) }

    fun wipe() = buf.fill(0)
}

/**
 * Rewrites an animated GIF, WebP or APNG to the parts a decoder needs (`docs/protocols/attachments.md`,
 * "On the device"). Nothing is decoded or re-encoded: chunks and blocks that stay are copied byte
 * for byte, the rest are left out.
 *
 * - GIF: the header, the logical screen, the colour tables, graphic control extensions, image
 *   descriptors with their data, the `NETSCAPE2.0` loop extension and the trailer. Comment,
 *   plain-text and every other application extension go.
 * - WebP: `VP8X` (its ICC, EXIF and XMP flags cleared), `ANIM`, `ANMF` (reduced to its `ALPH`, `VP8`
 *   and `VP8L` parts), `ALPH`, `VP8` and `VP8L`. `EXIF`, `XMP ` and `ICCP` go.
 * - APNG: `IHDR`, `acTL`, `fcTL`, `fdAT`, `IDAT`, `PLTE`, `tRNS` and `IEND`. Every other chunk goes.
 *
 * Every kept part is written in its canonical form, and the rules are those of navia's
 * `blob/animated.rs`. A structure that is malformed, a frame outside its canvas, or a canvas over
 * 16 384 px a side or 50 MP, gives null. It reads lengths and markers only; its scratch buffers
 * are sized to the input, so they never grow, and are zeroed when the rewrite is done.
 */
internal object AnimatedImageSanitizer {

    private const val MAX_SIDE = 16_384
    private const val MAX_PIXELS = 50_000_000L

    /**
     * [bytes] up to [length], sniffed as GIF, WebP or PNG and rewritten; null when it is none of them, breaks off, or
     * is not the format [claimedMediaType] names (when given).
     */
    fun sanitize(bytes: ByteArray, length: Int = bytes.size, claimedMediaType: String? = null): SanitizedAnimation? {
        val rewritten = when (MediaSniffer.sniff(bytes, length)) {
            SniffedType.GIF -> gif(bytes, length)?.let { Triple(it.first, AnimatedImageTypes.GIF, it.second) }
            SniffedType.WEBP -> webp(bytes, length)?.let { Triple(it.first, AnimatedImageTypes.WEBP, it.second) }
            SniffedType.PNG -> png(bytes, length)?.let { Triple(it.first, AnimatedImageTypes.APNG, it.second) }
            else -> null
        } ?: return null
        if (claimedMediaType != null && claimedMediaType != rewritten.second) return null
        val (width, height) = rewritten.third
        if (width !in 1..MAX_SIDE || height !in 1..MAX_SIDE || width.toLong() * height > MAX_PIXELS) return null
        return SanitizedAnimation(rewritten.first, rewritten.second, width, height)
    }

    /**
     * The PNG an APNG [bytes] holds for a viewer that does not animate: the same chunks without
     * `acTL`, `fcTL` and `fdAT`. [bytes] must be a sanitized APNG; null when they are not a PNG.
     */
    fun defaultImageOf(bytes: ByteArray): ByteArray? {
        if (MediaSniffer.sniff(bytes, bytes.size) != SniffedType.PNG) return null
        val out = Scratch(bytes.size)
        try {
            out.write(bytes, 0, PNG_SIGNATURE_SIZE)
            var position = PNG_SIGNATURE_SIZE
            while (position + PNG_CHUNK_OVERHEAD <= bytes.size) {
                val end = position + PNG_CHUNK_OVERHEAD + be32(bytes, position).toInt()
                val type = String(bytes, position + 4, 4, Charsets.US_ASCII)
                if (type != "acTL" && type != "fcTL" && type != "fdAT") out.write(bytes, position, end - position)
                position = end
            }
            return out.take()
        } finally {
            out.wipe()
        }
    }

    // GIF

    private const val GIF_HEADER_SIZE = 13
    private const val GIF_IMAGE_DESCRIPTOR_SIZE = 10
    private const val GIF_IMAGE = 0x2C
    private const val GIF_EXTENSION = 0x21
    private const val GIF_TRAILER = 0x3B
    private const val GIF_GRAPHIC_CONTROL = 0xF9
    private const val GIF_APPLICATION = 0xFF
    private const val GIF_APPLICATION_ID_SIZE = 11
    private const val GIF_GRAPHIC_CONTROL_SIZE = 8
    private const val GIF_LOOP_EXTENSION_SIZE = 19
    private val GIF_LOOP_ID = "NETSCAPE2.0".toByteArray(Charsets.US_ASCII)

    private fun gif(bytes: ByteArray, length: Int): Pair<ByteArray, Pair<Int, Int>>? {
        if (length < GIF_HEADER_SIZE) return null
        val out = Scratch(length)
        try {
            val width = le16(bytes, 6)
            val height = le16(bytes, 8)
            var position = GIF_HEADER_SIZE + colourTableSize(bytes[10])
            if (position > length) return null
            out.write(bytes, 0, position)

            var frames = 0
            while (position < length) {
                when (bytes[position].toInt() and 0xFF) {
                    GIF_TRAILER -> {
                        if (frames == 0) return null
                        out.write(GIF_TRAILER)
                        return out.take() to (width to height)
                    }
                    GIF_IMAGE -> {
                        if (position + GIF_IMAGE_DESCRIPTOR_SIZE >= length) return null
                        if (le16(bytes, position + 1) + le16(bytes, position + 5) > width || le16(bytes, position + 3) + le16(bytes, position + 7) > height) return null
                        val dataStart = position + GIF_IMAGE_DESCRIPTOR_SIZE + colourTableSize(bytes[position + 9]) + 1
                        val end = afterGifSubBlocks(bytes, length, dataStart) ?: return null
                        out.write(bytes, position, end - position)
                        position = end
                        frames++
                    }
                    GIF_EXTENSION -> {
                        if (position + 2 >= length) return null
                        val label = bytes[position + 1].toInt() and 0xFF
                        val end = afterGifSubBlocks(bytes, length, position + 2) ?: return null
                        if (label == GIF_GRAPHIC_CONTROL) {
                            if (end - position != GIF_GRAPHIC_CONTROL_SIZE || bytes[position + 2].toInt() != 4) return null
                            out.write(bytes, position, 3)
                            out.write(bytes[position + 3].toInt() and 0x1F)
                            out.write(bytes, position + 4, end - position - 4)
                        } else if (label == GIF_APPLICATION && isLoopExtension(bytes, position, end)) {
                            out.write(bytes, position, end - position)
                        }
                        position = end
                    }
                    else -> return null
                }
            }
            return null
        } finally {
            out.wipe()
        }
    }

    private fun isLoopExtension(bytes: ByteArray, start: Int, end: Int): Boolean {
        val idAt = start + 3
        if (end - start != GIF_LOOP_EXTENSION_SIZE || (bytes[start + 2].toInt() and 0xFF) != GIF_APPLICATION_ID_SIZE) return false
        val oneSubBlock = bytes[idAt + GIF_APPLICATION_ID_SIZE].toInt() == 3 && bytes[idAt + GIF_APPLICATION_ID_SIZE + 1].toInt() == 1
        return oneSubBlock && GIF_LOOP_ID.indices.all { bytes[idAt + it] == GIF_LOOP_ID[it] }
    }

    private fun colourTableSize(packed: Byte): Int {
        val value = packed.toInt() and 0xFF
        return if (value and 0x80 != 0) 3 shl ((value and 0x07) + 1) else 0
    }

    /** Where the sub-blocks that start at [start] end, past their zero-length terminator; null when they break off. */
    private fun afterGifSubBlocks(bytes: ByteArray, length: Int, start: Int): Int? {
        var position = start
        while (position < length) {
            val size = bytes[position].toInt() and 0xFF
            position += 1 + size
            if (size == 0) return position.takeIf { it <= length }
        }
        return null
    }

    private fun le16(bytes: ByteArray, at: Int) = (bytes[at].toInt() and 0xFF) or ((bytes[at + 1].toInt() and 0xFF) shl 8)

    // WebP

    private const val RIFF_HEADER_SIZE = 12
    private const val CHUNK_HEADER_SIZE = 8
    private const val VP8X_PAYLOAD_SIZE = 10
    private const val VP8X_KEPT_FLAGS = 0x10 or 0x02
    private const val ANIM_PAYLOAD_SIZE = 6
    private const val ANMF_HEADER_SIZE = 16
    private const val ANMF_KEPT_FLAGS = 0x03
    private val WEBP_FRAME_PARTS = setOf("ALPH", "VP8 ", "VP8L")

    private fun webp(bytes: ByteArray, length: Int): Pair<ByteArray, Pair<Int, Int>>? {
        if (length < RIFF_HEADER_SIZE + CHUNK_HEADER_SIZE) return null
        val riffEnd = minOf(length.toLong(), 8L + le32(bytes, 4)).toInt()
        val body = Scratch(length)
        val out = Scratch(length)
        try {
            var canvas: Pair<Int, Int>? = null
            var animation = false
            var frames = 0
            var stills = 0

            var position = RIFF_HEADER_SIZE
            while (position + CHUNK_HEADER_SIZE <= riffEnd) {
                val type = String(bytes, position, 4, Charsets.US_ASCII)
                val size = le32(bytes, position + 4)
                val payload = position + CHUNK_HEADER_SIZE
                if (payload + size > riffEnd) return null
                val chunkSize = size.toInt()
                when (type) {
                    "VP8X" -> {
                        if (canvas != null || body.size() != 0 || chunkSize != VP8X_PAYLOAD_SIZE) return null
                        canvas = (le24(bytes, payload + 4) + 1) to (le24(bytes, payload + 7) + 1)
                        writeRiffHeader(body, type, VP8X_PAYLOAD_SIZE)
                        body.write(bytes[payload].toInt() and VP8X_KEPT_FLAGS)
                        body.write(0)
                        body.write(0)
                        body.write(0)
                        body.write(bytes, payload + 4, VP8X_PAYLOAD_SIZE - 4)
                    }
                    "ANIM" -> {
                        if (animation || canvas == null || chunkSize != ANIM_PAYLOAD_SIZE) return null
                        animation = true
                        writeRiffChunk(body, type, bytes, payload, chunkSize)
                    }
                    "ALPH" -> writeRiffChunk(body, type, bytes, payload, chunkSize)
                    "ANMF" -> {
                        val frame = webpFrame(bytes, payload, chunkSize, canvas ?: return null) ?: return null
                        try {
                            writeRiffChunk(body, type, frame, 0, frame.size)
                        } finally {
                            frame.fill(0)
                        }
                        frames++
                    }
                    "VP8 ", "VP8L" -> {
                        if (canvas == null) canvas = pictureSize(bytes, payload, chunkSize, type) ?: return null
                        writeRiffChunk(body, type, bytes, payload, chunkSize)
                        stills++
                    }
                }
                position = (payload + size + (size and 1L)).toInt()
            }
            val size = canvas ?: return null
            if (stills > 1 || (stills == 1 && frames > 0) || (stills == 0 && frames == 0)) return null
            out.write("RIFF".toByteArray(Charsets.US_ASCII))
            out.write(le32Bytes(4 + body.size()))
            out.write("WEBP".toByteArray(Charsets.US_ASCII))
            body.writeTo(out)
            return out.take() to size
        } finally {
            body.wipe()
            out.wipe()
        }
    }

    /** An `ANMF` payload reduced to its 16-byte header and its [WEBP_FRAME_PARTS], in a frame inside [canvas]; null when it breaks off or has not one bitstream. */
    private fun webpFrame(bytes: ByteArray, payload: Int, size: Int, canvas: Pair<Int, Int>): ByteArray? {
        if (size < ANMF_HEADER_SIZE) return null
        val x = 2 * le24(bytes, payload)
        val y = 2 * le24(bytes, payload + 3)
        val width = le24(bytes, payload + 6) + 1
        val height = le24(bytes, payload + 9) + 1
        if (x + width > canvas.first || y + height > canvas.second) return null
        var bitstreams = 0
        var alphas = 0
        val out = Scratch(size)
        try {
            out.write(bytes, payload, ANMF_HEADER_SIZE - 1)
            out.write(bytes[payload + ANMF_HEADER_SIZE - 1].toInt() and ANMF_KEPT_FLAGS)
            var position = payload + ANMF_HEADER_SIZE
            val end = payload + size
            while (position + CHUNK_HEADER_SIZE <= end) {
                val type = String(bytes, position, 4, Charsets.US_ASCII)
                val partSize = le32(bytes, position + 4)
                val partPayload = position + CHUNK_HEADER_SIZE
                if (partPayload + partSize > end) return null
                if (type in WEBP_FRAME_PARTS) {
                    if (type == "ALPH") alphas++ else bitstreams++
                    writeRiffChunk(out, type, bytes, partPayload, partSize.toInt())
                }
                position = (partPayload + partSize + (partSize and 1L)).toInt()
            }
            return if (bitstreams == 1 && alphas <= 1) out.take() else null
        } finally {
            out.wipe()
        }
    }

    /** The size a plain `VP8 ` or `VP8L` picture names, for a file with no `VP8X`. */
    private fun pictureSize(bytes: ByteArray, payload: Int, size: Int, type: String): Pair<Int, Int>? = when {
        type == "VP8L" && size >= 5 && bytes[payload] == 0x2F.toByte() -> {
            val bits = le32(bytes, payload + 1).toInt()
            ((bits and 0x3FFF) + 1) to (((bits shr 14) and 0x3FFF) + 1)
        }
        type == "VP8 " && size >= 10 && bytes[payload + 3] == 0x9D.toByte() && bytes[payload + 4] == 0x01.toByte() && bytes[payload + 5] == 0x2A.toByte() ->
            (le16(bytes, payload + 6) and 0x3FFF) to (le16(bytes, payload + 8) and 0x3FFF)
        else -> null
    }

    private fun writeRiffHeader(out: ByteArrayOutputStream, type: String, size: Int) {
        out.write(type.toByteArray(Charsets.US_ASCII))
        out.write(le32Bytes(size))
    }

    private fun writeRiffChunk(out: ByteArrayOutputStream, type: String, source: ByteArray, from: Int, size: Int) {
        writeRiffHeader(out, type, size)
        out.write(source, from, size)
        if (size % 2 == 1) out.write(0)
    }

    private fun le32(bytes: ByteArray, at: Int): Long = ByteBuffer.wrap(bytes, at, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFF_FFFFL

    private fun le24(bytes: ByteArray, at: Int) = le16(bytes, at) or ((bytes[at + 2].toInt() and 0xFF) shl 16)

    private fun le32Bytes(value: Int): ByteArray = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array()

    // APNG

    private const val PNG_SIGNATURE_SIZE = 8
    private const val PNG_CHUNK_OVERHEAD = 12
    private const val PNG_IHDR_SIZE = 13L
    private const val PNG_ACTL_SIZE = 8L
    private const val PNG_FCTL_SIZE = 26L
    private const val PNG_MAX_CHUNK = 0x7FFF_FFFFL
    private val PNG_KEPT = setOf("IHDR", "acTL", "fcTL", "fdAT", "IDAT", "PLTE", "tRNS", "IEND")

    private fun be32(bytes: ByteArray, at: Int): Long = ByteBuffer.wrap(bytes, at, 4).int.toLong() and 0xFFFF_FFFFL

    /** An APNG rewritten; null for a PNG without an `acTL`, which is a still, and for a structure that breaks off. */
    private fun png(bytes: ByteArray, length: Int): Pair<ByteArray, Pair<Int, Int>>? {
        if (length < PNG_SIGNATURE_SIZE + PNG_CHUNK_OVERHEAD + PNG_IHDR_SIZE) return null
        val out = Scratch(length)
        try {
            out.write(bytes, 0, PNG_SIGNATURE_SIZE)
            var size: Pair<Int, Int>? = null
            var control = false
            var data = false
            var position = PNG_SIGNATURE_SIZE
            while (position + PNG_CHUNK_OVERHEAD <= length) {
                val chunkLength = be32(bytes, position)
                val type = String(bytes, position + 4, 4, Charsets.US_ASCII)
                val end = position + PNG_CHUNK_OVERHEAD + chunkLength
                if (end > length || chunkLength > PNG_MAX_CHUNK) return null
                if (size == null && type != "IHDR") return null
                when (type) {
                    "IHDR" -> {
                        if (size != null || chunkLength != PNG_IHDR_SIZE) return null
                        size = be32(bytes, position + 8).toInt() to be32(bytes, position + 12).toInt()
                    }
                    "acTL" -> {
                        if (data || control || chunkLength != PNG_ACTL_SIZE) return null
                        control = true
                    }
                    "fcTL" -> {
                        if (chunkLength != PNG_FCTL_SIZE) return null
                        val canvas = size ?: return null
                        val at = position + 8
                        if (be32(bytes, at + 12) + be32(bytes, at + 4) > canvas.first.toLong() || be32(bytes, at + 16) + be32(bytes, at + 8) > canvas.second.toLong()) return null
                    }
                    "IDAT" -> data = true
                    "IEND" -> if (chunkLength != 0L) return null
                }
                if (type in PNG_KEPT) out.write(bytes, position, (end - position).toInt())
                if (type == "IEND") return if (control && data) out.take() to (size ?: return null) else null
                position = end.toInt()
            }
            return null
        } finally {
            out.wipe()
        }
    }
}

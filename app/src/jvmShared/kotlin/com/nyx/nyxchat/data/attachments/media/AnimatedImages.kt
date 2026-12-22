package com.nyx.nyxchat.data.attachments.media

import com.nyx.nyxchat.data.attachments.crypto.SniffedType
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Whether a picked image is animated, read from its own bytes (`docs/protocols/attachments.md`, "On the device": an animated
 * GIF or WebP goes as a file, never as a re-encoded photo). `BitmapFactory`, the decoder of API 26
 * and 27, reports no animation and decodes the first frame, so [ImageReencoder] asks here first, on
 * every API level; on API 28+ `ImageDecoder` adds its own answer, which covers HEIF and AVIF
 * sequences too.
 *
 * - PNG: an `acTL` chunk before the first `IDAT` (an APNG).
 * - GIF: a second image descriptor, whatever its extensions say.
 * - WebP: the animation flag of a `VP8X` chunk, or an `ANIM` or `ANMF` chunk.
 *
 * A structure that breaks off answers "still": the decoder then reads what it can of it. It reads
 * lengths and markers only and allocates nothing in proportion to the image.
 */
internal object AnimatedImages {

    /** Whether the first [length] bytes of [bytes], sniffed as [format], hold an animated image. */
    fun isAnimated(bytes: ByteArray, length: Int, format: SniffedType): Boolean = when (format) {
        SniffedType.PNG -> isAnimatedPng(bytes, length)
        SniffedType.GIF -> isAnimatedGif(bytes, length)
        SniffedType.WEBP -> isAnimatedWebp(bytes, length)
        else -> false
    }

    // PNG

    private const val PNG_SIGNATURE_SIZE = 8
    private const val PNG_CHUNK_HEADER_SIZE = 8
    private const val PNG_CRC_SIZE = 4

    private fun isAnimatedPng(bytes: ByteArray, length: Int): Boolean {
        var position = PNG_SIGNATURE_SIZE.toLong()
        while (position + PNG_CHUNK_HEADER_SIZE <= length) {
            val at = position.toInt()
            val chunkLength = ByteBuffer.wrap(bytes, at, 4).int.toLong() and 0xFFFF_FFFFL
            val type = String(bytes, at + 4, 4, Charsets.US_ASCII)
            if (type == "acTL") return true
            if (type == "IDAT") return false
            position += PNG_CHUNK_HEADER_SIZE + chunkLength + PNG_CRC_SIZE
        }
        return false
    }

    // GIF

    /** The signature and the logical screen descriptor. */
    private const val GIF_HEADER_SIZE = 13

    /** The logical screen descriptor's packed byte, which says whether a global colour table follows. */
    private const val GIF_SCREEN_PACKED = 10

    /** An image descriptor: the separator, its position and size, and its packed byte. */
    private const val GIF_IMAGE_DESCRIPTOR_SIZE = 10
    private const val GIF_IMAGE_PACKED = 9

    private const val GIF_IMAGE = 0x2C
    private const val GIF_EXTENSION = 0x21

    /** Walks the blocks after the header: a second image descriptor before the trailer makes it animated. */
    private fun isAnimatedGif(bytes: ByteArray, length: Int): Boolean {
        if (length < GIF_HEADER_SIZE) return false
        var position = GIF_HEADER_SIZE + colourTableSize(bytes[GIF_SCREEN_PACKED])
        var frames = 0
        while (position < length) {
            when (bytes[position].toInt() and 0xFF) {
                GIF_IMAGE -> {
                    if (++frames > 1) return true
                    if (position + GIF_IMAGE_DESCRIPTOR_SIZE >= length) return false
                    // The descriptor, its local colour table, and the LZW minimum code size before the data
                    val dataStart = position + GIF_IMAGE_DESCRIPTOR_SIZE + colourTableSize(bytes[position + GIF_IMAGE_PACKED]) + 1
                    position = afterSubBlocks(bytes, length, dataStart) ?: return false
                }
                // The introducer and the label, then the extension's sub-blocks
                GIF_EXTENSION -> position = afterSubBlocks(bytes, length, position + 2) ?: return false
                // The trailer, or something no decoder reads past
                else -> return false
            }
        }
        return false
    }

    /** The bytes of the colour table that a packed byte announces: three for each of its 2^(n+1) entries, or none. */
    private fun colourTableSize(packed: Byte): Int {
        val value = packed.toInt() and 0xFF
        return if (value and 0x80 != 0) 3 shl ((value and 0x07) + 1) else 0
    }

    /** Where the sub-blocks that start at [start] end, past their zero-length terminator; null when they break off. */
    private fun afterSubBlocks(bytes: ByteArray, length: Int, start: Int): Int? {
        var position = start
        while (position < length) {
            val size = bytes[position].toInt() and 0xFF
            position += 1 + size
            if (size == 0) return position
        }
        return null
    }

    // WebP

    /** `RIFF`, the file size and `WEBP`. */
    private const val WEBP_HEADER_SIZE = 12
    private const val RIFF_CHUNK_HEADER_SIZE = 8

    /** The animation bit of the `VP8X` flags. */
    private const val VP8X_ANIMATION = 0x02

    private fun isAnimatedWebp(bytes: ByteArray, length: Int): Boolean {
        var position = WEBP_HEADER_SIZE.toLong()
        while (position + RIFF_CHUNK_HEADER_SIZE <= length) {
            val at = position.toInt()
            val type = String(bytes, at, 4, Charsets.US_ASCII)
            val size = ByteBuffer.wrap(bytes, at + 4, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFF_FFFFL
            when (type) {
                "ANIM", "ANMF" -> return true
                "VP8X" -> if (at + RIFF_CHUNK_HEADER_SIZE < length && bytes[at + RIFF_CHUNK_HEADER_SIZE].toInt() and VP8X_ANIMATION != 0) return true
            }
            // A chunk of odd size is padded to an even one
            position += RIFF_CHUNK_HEADER_SIZE + size + (size and 1)
        }
        return false
    }
}

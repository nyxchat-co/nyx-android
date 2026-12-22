package com.nyx.nyxchat.data.attachments.media

import com.nyx.nyxchat.data.attachments.crypto.MediaSniffer
import com.nyx.nyxchat.data.attachments.crypto.SniffedType
import com.nyx.nyxchat.data.attachments.decode.ImageFormat
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32

/** What happens to a frame's rectangle before the next frame is drawn. */
internal enum class FrameDispose { KEEP, BACKGROUND, PREVIOUS }

/** How a frame's pixels meet the canvas: [SOURCE] replaces the rectangle, [OVER] composites onto it. */
internal enum class FrameBlend { SOURCE, OVER }

/**
 * One frame of an animation: its rectangle on the canvas, how long it shows, how it meets the canvas and leaves it,
 * and [still], a standalone one-frame image of [format] that holds only this frame's pixels at
 * `0, 0`. The isolated decoder takes [still] like any other still.
 */
internal class AnimationFrame(
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    val delayMillis: Int,
    val dispose: FrameDispose,
    val blend: FrameBlend,
    val format: ImageFormat,
    val still: ByteArray,
)

/**
 * A sanitized animation as frames. [plays] is how many times the frames play in all, 0 for for ever.
 * [wipe] zeroes every still.
 */
internal class SplitAnimation(val width: Int, val height: Int, val plays: Int, val frames: List<AnimationFrame>) {
    fun wipe() = frames.forEach { it.still.fill(0) }
}

/**
 * Splits a sanitized GIF, WebP or APNG ([AnimatedImageSanitizer]) into [SplitAnimation] frames
 * (`docs/protocols/attachments.md`, "On the device"), so that every frame can be decoded in the
 * isolated process as a plain still and composited in the app. Nothing is decoded here: it reads
 * lengths and markers, copies bytes, and for an APNG turns each `fdAT` into an `IDAT` with a new CRC.
 *
 * Delays follow what browsers do for every animated format: a frame of 10 ms or less plays for
 * 100 ms, so that a file of zero delays cannot spin the decoder.
 * A structure that does not parse, a frame outside its canvas or more than [MAX_FRAMES] frames
 * gives null.
 */
internal object AnimationFrames {

    const val MAX_FRAMES = 2_048

    private const val GIF_MIN_DELAY_MS = 10
    private const val GIF_SLOW_DELAY_MS = 100

    fun split(bytes: ByteArray): SplitAnimation? = try {
        val animation = when (MediaSniffer.sniff(bytes)) {
            SniffedType.GIF -> gif(bytes)
            SniffedType.WEBP -> webp(bytes)
            SniffedType.PNG -> png(bytes)
            else -> null
        }
        animation?.takeIf { it.frames.isNotEmpty() && it.frames.size <= MAX_FRAMES && it.frames.all { frame -> frame.fits(it.width, it.height) } }
    } catch (e: RuntimeException) {
        null
    }

    private fun AnimationFrame.fits(canvasWidth: Int, canvasHeight: Int) = width >= 1 && height >= 1 && x >= 0 && y >= 0 && x.toLong() + width <= canvasWidth && y.toLong() + height <= canvasHeight

    /** The delay a GIF frame of [hundredths] of a second shows for. */
    fun gifDelayMillis(hundredths: Int): Int = playDelayMillis(hundredths * 10)

    private fun playDelayMillis(millis: Int): Int = if (millis <= GIF_MIN_DELAY_MS) GIF_SLOW_DELAY_MS else millis

    // GIF

    private const val GIF_HEADER_SIZE = 13
    private const val GIF_IMAGE_DESCRIPTOR_SIZE = 10
    private const val GIF_IMAGE = 0x2C
    private const val GIF_EXTENSION = 0x21
    private const val GIF_TRAILER = 0x3B
    private const val GIF_GRAPHIC_CONTROL = 0xF9
    private const val GIF_APPLICATION = 0xFF
    private const val GIF_GRAPHIC_CONTROL_SIZE = 8
    private const val GIF_LOOP_EXTENSION_SIZE = 19
    private const val GIF_DISPOSAL_MASK = 0x1C

    private fun gif(bytes: ByteArray): SplitAnimation? {
        val length = bytes.size
        if (length < GIF_HEADER_SIZE) return null
        val width = le16(bytes, 6)
        val height = le16(bytes, 8)
        val tableEnd = GIF_HEADER_SIZE + gifTableSize(bytes[10])
        if (tableEnd > length) return null
        var plays = 1
        var control = -1
        val frames = ArrayList<AnimationFrame>()
        var position = tableEnd
        while (position < length) {
            when (bytes[position].toInt() and 0xFF) {
                GIF_TRAILER -> return SplitAnimation(width, height, plays, frames)
                GIF_EXTENSION -> {
                    val label = bytes[position + 1].toInt() and 0xFF
                    val end = afterSubBlocks(bytes, length, position + 2) ?: return null
                    if (label == GIF_GRAPHIC_CONTROL && end - position == GIF_GRAPHIC_CONTROL_SIZE) control = position
                    if (label == GIF_APPLICATION && end - position == GIF_LOOP_EXTENSION_SIZE) {
                        val repeats = le16(bytes, position + 16)
                        plays = if (repeats == 0) 0 else repeats + 1
                    }
                    position = end
                }
                GIF_IMAGE -> {
                    if (frames.size >= MAX_FRAMES) return null
                    val dataStart = position + GIF_IMAGE_DESCRIPTOR_SIZE + gifTableSize(bytes[position + 9]) + 1
                    val end = afterSubBlocks(bytes, length, dataStart) ?: return null
                    frames += gifFrame(bytes, tableEnd, control, position, end)
                    control = -1
                    position = end
                }
                else -> return null
            }
        }
        return null
    }

    /** The frame whose image descriptor starts at [image] and whose blocks end at [end]; [control] is its graphic control extension or -1. */
    private fun gifFrame(bytes: ByteArray, tableEnd: Int, control: Int, image: Int, end: Int): AnimationFrame {
        val width = le16(bytes, image + 5)
        val height = le16(bytes, image + 7)
        val out = ByteArrayOutputStream(tableEnd + GIF_GRAPHIC_CONTROL_SIZE + (end - image) + 1)
        out.write(bytes, 0, 6)
        out.write(le16Bytes(width))
        out.write(le16Bytes(height))
        out.write(bytes, 10, tableEnd - 10)
        var delay = GIF_SLOW_DELAY_MS
        var dispose = FrameDispose.KEEP
        if (control >= 0) {
            val packed = bytes[control + 3].toInt() and 0xFF
            delay = gifDelayMillis(le16(bytes, control + 4))
            dispose = when ((packed and GIF_DISPOSAL_MASK) shr 2) {
                2 -> FrameDispose.BACKGROUND
                3 -> FrameDispose.PREVIOUS
                else -> FrameDispose.KEEP
            }
            out.write(bytes, control, 3)
            // Disposal belongs to the canvas the app keeps, not to a still
            out.write(packed and GIF_DISPOSAL_MASK.inv())
            out.write(bytes, control + 4, GIF_GRAPHIC_CONTROL_SIZE - 4)
        }
        out.write(bytes, image, 1)
        out.write(0)
        out.write(0)
        out.write(0)
        out.write(0)
        out.write(bytes, image + 5, end - image - 5)
        out.write(GIF_TRAILER)
        return AnimationFrame(le16(bytes, image + 1), le16(bytes, image + 3), width, height, delay, dispose, FrameBlend.OVER, ImageFormat.GIF, out.toByteArray())
    }

    private fun gifTableSize(packed: Byte): Int {
        val value = packed.toInt() and 0xFF
        return if (value and 0x80 != 0) 3 shl ((value and 0x07) + 1) else 0
    }

    private fun afterSubBlocks(bytes: ByteArray, length: Int, start: Int): Int? {
        var position = start
        while (position < length) {
            val size = bytes[position].toInt() and 0xFF
            position += 1 + size
            if (size == 0) return position.takeIf { it <= length }
        }
        return null
    }

    // WebP

    private const val RIFF_HEADER_SIZE = 12
    private const val CHUNK_HEADER_SIZE = 8
    private const val VP8X_ALPHA = 0x10
    private const val ANMF_HEADER_SIZE = 16

    private fun webp(bytes: ByteArray): SplitAnimation? {
        val length = bytes.size
        if (length < RIFF_HEADER_SIZE + CHUNK_HEADER_SIZE) return null
        val riffEnd = minOf(length.toLong(), 8L + le32(bytes, 4)).toInt()
        var canvas: Pair<Int, Int>? = null
        var plays = 0
        val frames = ArrayList<AnimationFrame>()
        var position = RIFF_HEADER_SIZE
        while (position + CHUNK_HEADER_SIZE <= riffEnd) {
            val type = String(bytes, position, 4, Charsets.US_ASCII)
            val size = le32(bytes, position + 4)
            val payload = position + CHUNK_HEADER_SIZE
            if (payload + size > riffEnd) return null
            when (type) {
                "VP8X" -> canvas = (le24(bytes, payload + 4) + 1) to (le24(bytes, payload + 7) + 1)
                "ANIM" -> plays = le16(bytes, payload + 4)
                "ANMF" -> {
                    if (frames.size >= MAX_FRAMES) return null
                    frames += webpFrame(bytes, payload, size.toInt()) ?: return null
                }
            }
            position = (payload + size + (size and 1L)).toInt()
        }
        val size = canvas ?: return null
        return SplitAnimation(size.first, size.second, plays, frames)
    }

    private fun webpFrame(bytes: ByteArray, payload: Int, size: Int): AnimationFrame? {
        if (size < ANMF_HEADER_SIZE) return null
        val width = le24(bytes, payload + 6) + 1
        val height = le24(bytes, payload + 9) + 1
        val flags = bytes[payload + 15].toInt()
        val body = ByteArrayOutputStream(size)
        var alpha = false
        var lossless = false
        var bitstreams = 0
        var position = payload + ANMF_HEADER_SIZE
        val end = payload + size
        while (position + CHUNK_HEADER_SIZE <= end) {
            val type = String(bytes, position, 4, Charsets.US_ASCII)
            val partSize = le32(bytes, position + 4)
            val partPayload = position + CHUNK_HEADER_SIZE
            if (partPayload + partSize > end) return null
            val whole = (CHUNK_HEADER_SIZE + partSize + (partSize and 1L)).toInt()
            when (type) {
                "ALPH" -> alpha = true
                "VP8 " -> bitstreams++
                "VP8L" -> {
                    bitstreams++
                    lossless = true
                }
            }
            if (type == "ALPH" || type == "VP8 " || type == "VP8L") body.write(bytes, position, whole)
            position += whole
        }
        if (bitstreams != 1) return null
        val vp8x = ByteBuffer.allocate(CHUNK_HEADER_SIZE + 10).order(ByteOrder.LITTLE_ENDIAN)
            .put("VP8X".toByteArray(Charsets.US_ASCII)).putInt(10)
            .put((if (alpha || lossless) VP8X_ALPHA else 0).toByte()).put(0).put(0).put(0)
            .put(le24Bytes(width - 1)).put(le24Bytes(height - 1)).array()
        val still = ByteArrayOutputStream(RIFF_HEADER_SIZE + vp8x.size + body.size())
        still.write("RIFF".toByteArray(Charsets.US_ASCII))
        still.write(le32Bytes(4 + vp8x.size + body.size()))
        still.write("WEBP".toByteArray(Charsets.US_ASCII))
        still.write(vp8x)
        body.writeTo(still)
        return AnimationFrame(
            x = 2 * le24(bytes, payload),
            y = 2 * le24(bytes, payload + 3),
            width = width,
            height = height,
            delayMillis = playDelayMillis(le24(bytes, payload + 12)),
            dispose = if (flags and 1 != 0) FrameDispose.BACKGROUND else FrameDispose.KEEP,
            blend = if (flags and 2 != 0) FrameBlend.SOURCE else FrameBlend.OVER,
            format = ImageFormat.WEBP,
            still = still.toByteArray(),
        )
    }

    // APNG

    private const val PNG_SIGNATURE_SIZE = 8
    private const val PNG_CHUNK_OVERHEAD = 12
    private const val PNG_FCTL_SIZE = 26

    private fun png(bytes: ByteArray): SplitAnimation? {
        val length = bytes.size
        var canvas: Pair<Int, Int>? = null
        var header = ByteArray(0)
        var plays = 0
        val shared = ByteArrayOutputStream()
        val frames = ArrayList<AnimationFrame>()
        var current: PngFrameParts? = null
        var position = PNG_SIGNATURE_SIZE
        while (position + PNG_CHUNK_OVERHEAD <= length) {
            val chunkLength = be32(bytes, position)
            val end = position + PNG_CHUNK_OVERHEAD + chunkLength
            if (end > length) return null
            val type = String(bytes, position + 4, 4, Charsets.US_ASCII)
            val data = position + 8
            val size = chunkLength.toInt()
            when (type) {
                "IHDR" -> {
                    canvas = be32(bytes, data).toInt() to be32(bytes, data + 4).toInt()
                    header = bytes.copyOfRange(data, data + size)
                }
                "acTL" -> plays = be32(bytes, data + 4).toInt()
                "PLTE", "tRNS" -> shared.write(bytes, position, (end - position).toInt())
                "fcTL" -> {
                    if (size != PNG_FCTL_SIZE) return null
                    current?.let { frames += it.build(header, shared.toByteArray()) ?: return null }
                    if (frames.size >= MAX_FRAMES) return null
                    current = PngFrameParts(bytes, data)
                }
                "IDAT" -> current?.data?.add(bytes.copyOfRange(data, data + size))
                "fdAT" -> {
                    if (size < 4) return null
                    current?.data?.add(bytes.copyOfRange(data + 4, data + size))
                }
                "IEND" -> {
                    current?.let { frames += it.build(header, shared.toByteArray()) ?: return null }
                    val shown = canvas ?: return null
                    return SplitAnimation(shown.first, shown.second, plays, frames)
                }
            }
            position = end.toInt()
        }
        return null
    }

    /** The fields of an `fcTL` and the image data that follows it, until the frame is built. */
    private class PngFrameParts(bytes: ByteArray, at: Int) {
        val width = be32(bytes, at + 4).toInt()
        val height = be32(bytes, at + 8).toInt()
        val x = be32(bytes, at + 12).toInt()
        val y = be32(bytes, at + 16).toInt()
        val delayNumerator = be16(bytes, at + 20)
        val delayDenominator = be16(bytes, at + 22).let { if (it == 0) 100 else it }
        val dispose = when (bytes[at + 24].toInt()) {
            1 -> FrameDispose.BACKGROUND
            2 -> FrameDispose.PREVIOUS
            else -> FrameDispose.KEEP
        }
        val blend = if (bytes[at + 25].toInt() == 1) FrameBlend.OVER else FrameBlend.SOURCE
        val data = ArrayList<ByteArray>()

        /** A PNG of this frame: the header with this frame's size, the shared palette chunks, the data as `IDAT`s. */
        fun build(header: ByteArray, shared: ByteArray): AnimationFrame? {
            if (data.isEmpty() || header.size != 13 || width < 1 || height < 1) return null
            val out = ByteArrayOutputStream(shared.size + data.sumOf { it.size + PNG_CHUNK_OVERHEAD } + 64)
            out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
            val ihdr = header.copyOf()
            ByteBuffer.wrap(ihdr).putInt(width).putInt(height)
            writePngChunk(out, "IHDR", ihdr)
            out.write(shared)
            data.forEach { writePngChunk(out, "IDAT", it) }
            writePngChunk(out, "IEND", ByteArray(0))
            val delay = (delayNumerator * 1000L / delayDenominator).toInt()
            return AnimationFrame(x, y, width, height, playDelayMillis(delay), dispose, blend, ImageFormat.PNG, out.toByteArray())
        }
    }

    private fun writePngChunk(out: ByteArrayOutputStream, type: String, data: ByteArray) {
        val name = type.toByteArray(Charsets.US_ASCII)
        out.write(ByteBuffer.allocate(4).putInt(data.size).array())
        out.write(name)
        out.write(data)
        val crc = CRC32().apply {
            update(name)
            update(data)
        }
        out.write(ByteBuffer.allocate(4).putInt(crc.value.toInt()).array())
    }

    // numbers

    private fun le16(bytes: ByteArray, at: Int) = (bytes[at].toInt() and 0xFF) or ((bytes[at + 1].toInt() and 0xFF) shl 8)

    private fun le24(bytes: ByteArray, at: Int) = le16(bytes, at) or ((bytes[at + 2].toInt() and 0xFF) shl 16)

    private fun le32(bytes: ByteArray, at: Int): Long = ByteBuffer.wrap(bytes, at, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFF_FFFFL

    private fun be32(bytes: ByteArray, at: Int): Long = ByteBuffer.wrap(bytes, at, 4).int.toLong() and 0xFFFF_FFFFL

    private fun be16(bytes: ByteArray, at: Int) = ((bytes[at].toInt() and 0xFF) shl 8) or (bytes[at + 1].toInt() and 0xFF)

    private fun le16Bytes(value: Int) = byteArrayOf(value.toByte(), (value shr 8).toByte())

    private fun le24Bytes(value: Int) = byteArrayOf(value.toByte(), (value shr 8).toByte(), (value shr 16).toByte())

    private fun le32Bytes(value: Int): ByteArray = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array()
}

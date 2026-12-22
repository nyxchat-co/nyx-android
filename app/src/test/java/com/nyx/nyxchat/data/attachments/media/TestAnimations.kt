package com.nyx.nyxchat.data.attachments.media

import android.graphics.Bitmap
import android.graphics.Color
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.Deflater

/** A frame of a test animation: where it lies, its colour, and how it is timed and composited. */
internal class TestFrame(
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    val color: Int,
    /** GIF: hundredths of a second. WebP: milliseconds. APNG: numerator over a denominator of 100, or [apngDenominator]. */
    val delay: Int,
    /** 0 keep, 1 background, 2 previous: the APNG numbering, mapped for the other formats. */
    val dispose: Int = 0,
    val over: Boolean = true,
    val apngDenominator: Int = 100,
)

/** Animated GIF, WebP and APNG files built by hand, for the frame splitter and the compositor. */
internal object TestAnimations {

    val RED = Color.rgb(255, 0, 0)
    val GREEN = Color.rgb(0, 255, 0)
    val BLUE = Color.rgb(0, 0, 255)

    private val GIF_PALETTE = intArrayOf(RED, GREEN, BLUE, Color.WHITE)

    private fun ascii(text: String) = text.toByteArray(Charsets.US_ASCII)

    private fun le16(value: Int) = byteArrayOf(value.toByte(), (value shr 8).toByte())

    private fun le24(value: Int) = byteArrayOf(value.toByte(), (value shr 8).toByte(), (value shr 16).toByte())

    private fun le32(value: Int) = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array()

    private fun be32(value: Int) = ByteBuffer.allocate(4).putInt(value).array()

    // GIF

    /** A GIF whose frames are solid colours of its 4-colour palette; [repeats] is the NETSCAPE loop count, or null for no extension. */
    fun gif(width: Int, height: Int, repeats: Int?, frames: List<TestFrame>): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(ascii("GIF89a"))
        out.write(le16(width))
        out.write(le16(height))
        out.write(byteArrayOf(0x81.toByte(), 0, 0))
        GIF_PALETTE.forEach { out.write(byteArrayOf(Color.red(it).toByte(), Color.green(it).toByte(), Color.blue(it).toByte())) }
        if (repeats != null) {
            out.write(byteArrayOf(0x21, 0xFF.toByte(), 11))
            out.write(ascii("NETSCAPE2.0"))
            out.write(byteArrayOf(3, 1))
            out.write(le16(repeats))
            out.write(0)
        }
        for (frame in frames) {
            val disposal = when (frame.dispose) {
                1 -> 2
                2 -> 3
                else -> 1
            }
            out.write(byteArrayOf(0x21, 0xF9.toByte(), 4, (disposal shl 2).toByte()))
            out.write(le16(frame.delay))
            out.write(byteArrayOf(0, 0))
            out.write(0x2C)
            out.write(le16(frame.x))
            out.write(le16(frame.y))
            out.write(le16(frame.width))
            out.write(le16(frame.height))
            out.write(0)
            out.write(lzw(IntArray(frame.width * frame.height) { GIF_PALETTE.indexOf(frame.color) }))
        }
        out.write(0x3B)
        return out.toByteArray()
    }

    /** LZW with a minimum code size of 2, a clear code after every two pixels so the codes stay three bits wide; as sub-blocks. */
    private fun lzw(pixels: IntArray): ByteArray {
        val codes = ArrayList<Int>()
        pixels.forEachIndexed { index, pixel ->
            if (index % 2 == 0) codes += 4
            codes += pixel
        }
        codes += 5
        val packed = ByteArrayOutputStream()
        var buffer = 0
        var bits = 0
        for (code in codes) {
            buffer = buffer or (code shl bits)
            bits += 3
            while (bits >= 8) {
                packed.write(buffer and 0xFF)
                buffer = buffer shr 8
                bits -= 8
            }
        }
        if (bits > 0) packed.write(buffer and 0xFF)
        val data = packed.toByteArray()
        val out = ByteArrayOutputStream()
        out.write(2)
        data.toList().chunked(255).forEach { block ->
            out.write(block.size)
            out.write(block.toByteArray())
        }
        out.write(0)
        return out.toByteArray()
    }

    // WebP

    /** An animated lossless WebP; [loops] is the ANIM loop count. */
    fun webp(width: Int, height: Int, loops: Int, frames: List<TestFrame>): ByteArray {
        val body = ByteArrayOutputStream()
        body.write(chunk("VP8X", byteArrayOf(0x12, 0, 0, 0) + le24(width - 1) + le24(height - 1)))
        body.write(chunk("ANIM", byteArrayOf(0, 0, 0, 0) + le16(loops)))
        for (frame in frames) {
            val flags = (if (frame.dispose == 1) 1 else 0) or (if (frame.over) 0 else 2)
            val payload = le24(frame.x / 2) + le24(frame.y / 2) + le24(frame.width - 1) + le24(frame.height - 1) + le24(frame.delay) +
                byteArrayOf(flags.toByte()) + losslessChunk(frame.width, frame.height, frame.color)
            body.write(chunk("ANMF", payload))
        }
        val out = ByteArrayOutputStream()
        out.write(ascii("RIFF"))
        out.write(le32(4 + body.size()))
        out.write(ascii("WEBP"))
        body.writeTo(out)
        return out.toByteArray()
    }

    /** The `VP8L` chunk (with its header) of a solid [width] × [height] picture, from the platform's own encoder. */
    private fun losslessChunk(width: Int, height: Int, color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        val file = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSLESS, 100, it) }.toByteArray()
        var position = 12
        while (position + 8 <= file.size) {
            val type = String(file, position, 4, Charsets.US_ASCII)
            val size = ByteBuffer.wrap(file, position + 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
            if (type == "VP8L") return file.copyOfRange(position, position + 8 + size + (size and 1))
            position += 8 + size + (size and 1)
        }
        error("no VP8L chunk")
    }

    private fun chunk(type: String, payload: ByteArray): ByteArray = ascii(type) + le32(payload.size) + payload + (if (payload.size % 2 == 1) byteArrayOf(0) else byteArrayOf())

    // APNG

    /**
     * An APNG of truecolour frames. [hiddenDefault] puts an `IDAT` before the first `fcTL`, as a file
     * whose still image is not part of the animation does; [plays] is the `acTL` play count.
     */
    fun apng(width: Int, height: Int, plays: Int, frames: List<TestFrame>, hiddenDefault: Boolean = false): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        out.write(pngChunk("IHDR", be32(width) + be32(height) + byteArrayOf(8, 6, 0, 0, 0)))
        out.write(pngChunk("acTL", be32(frames.size) + be32(plays)))
        var sequence = 0
        var firstData = !hiddenDefault
        if (hiddenDefault) out.write(pngChunk("IDAT", rawRgba(width, height, Color.BLACK)))
        for (frame in frames) {
            val control = be32(sequence++) + be32(frame.width) + be32(frame.height) + be32(frame.x) + be32(frame.y) +
                byteArrayOf((frame.delay shr 8).toByte(), frame.delay.toByte(), (frame.apngDenominator shr 8).toByte(), frame.apngDenominator.toByte(), frame.dispose.toByte(), (if (frame.over) 1 else 0).toByte())
            out.write(pngChunk("fcTL", control))
            val data = rawRgba(frame.width, frame.height, frame.color)
            if (firstData) {
                out.write(pngChunk("IDAT", data))
                firstData = false
            } else {
                out.write(pngChunk("fdAT", be32(sequence++) + data))
            }
        }
        out.write(pngChunk("IEND", ByteArray(0)))
        return out.toByteArray()
    }

    private fun rawRgba(width: Int, height: Int, color: Int): ByteArray {
        val row = byteArrayOf(0) + ByteArray(width * 4) { index ->
            when (index % 4) {
                0 -> Color.red(color)
                1 -> Color.green(color)
                2 -> Color.blue(color)
                else -> Color.alpha(color)
            }.toByte()
        }
        val raw = ByteArray(row.size * height) { row[it % row.size] }
        val deflater = Deflater()
        deflater.setInput(raw)
        deflater.finish()
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(1024)
        while (!deflater.finished()) out.write(buffer, 0, deflater.deflate(buffer))
        deflater.end()
        return out.toByteArray()
    }

    fun pngChunk(type: String, data: ByteArray): ByteArray {
        val crc = CRC32().apply {
            update(ascii(type))
            update(data)
        }
        return be32(data.size) + ascii(type) + data + be32(crc.value.toInt())
    }
}

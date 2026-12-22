package com.nyx.nyxchat.data.attachments.decode

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32
import java.util.zip.Deflater

/**
 * Hand-built PNG headers: the signature, an IHDR naming any size, one small IDAT and IEND, with
 * correct CRCs. Enough for anything that reads PNG headers; the IDAT holds one row of zeros, far
 * less than the header promises, so nothing here is an image of the size it names.
 */
internal object TestPng {

    private val SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

    /** An 8-bit RGBA header of [width] × [height]. */
    fun header(width: Int, height: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(SIGNATURE)
        val ihdr = ByteBuffer.allocate(13).putInt(width).putInt(height)
            .put(8) // bit depth
            .put(6) // colour type: RGBA
            .put(0) // compression
            .put(0) // filter
            .put(0) // interlace
            .array()
        out.write(chunk("IHDR", ihdr))
        out.write(chunk("IDAT", deflate(ByteArray(1 + 4 * minOf(width, 16)))))
        out.write(chunk("IEND", ByteArray(0)))
        return out.toByteArray()
    }

    private fun chunk(type: String, data: ByteArray): ByteArray {
        val typeBytes = type.toByteArray(Charsets.US_ASCII)
        val crc = CRC32().apply {
            update(typeBytes)
            update(data)
        }
        return ByteBuffer.allocate(12 + data.size)
            .putInt(data.size)
            .put(typeBytes)
            .put(data)
            .putInt(crc.value.toInt())
            .array()
    }

    private fun deflate(data: ByteArray): ByteArray {
        val deflater = Deflater().apply {
            setInput(data)
            finish()
        }
        val buffer = ByteArray(data.size + 64)
        val length = deflater.deflate(buffer)
        deflater.end()
        return buffer.copyOf(length)
    }
}

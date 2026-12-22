package com.nyx.nyxchat.data.attachments.crypto

import java.io.ByteArrayOutputStream

/**
 * Hand-built JPEG headers: SOI, a JFIF APP0, one quantisation table, a frame header, the start of
 * a scan and EOI. Enough for anything that reads JPEG headers; nothing here decodes pixels.
 */
internal object TestJpeg {

    fun header(width: Int, height: Int, sofMarker: Int = 0xC0, withFrame: Boolean = true, padding: Int = 0): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
        // APP0 JFIF, 16 bytes
        out.write(segment(0xE0, "JFIF".toByteArray() + byteArrayOf(0, 1, 1, 0, 0, 1, 0, 1, 0, 0)))
        // DQT, one 8-bit table
        out.write(segment(0xDB, byteArrayOf(0) + ByteArray(64) { 1 }))
        if (padding > 0) out.write(segment(0xFE, ByteArray(padding) { 0x20 }))
        if (withFrame) {
            out.write(
                segment(
                    sofMarker,
                    byteArrayOf(8, (height shr 8).toByte(), height.toByte(), (width shr 8).toByte(), width.toByte(), 1, 1, 0x11, 0),
                ),
            )
        }
        // SOS, a few entropy-coded bytes, EOI
        out.write(segment(0xDA, byteArrayOf(1, 1, 0, 0, 0x3F, 0)))
        out.write(byteArrayOf(0x12, 0x34, 0xFF.toByte(), 0xD9.toByte()))
        return out.toByteArray()
    }

    private fun segment(marker: Int, payload: ByteArray): ByteArray {
        val length = payload.size + 2
        return byteArrayOf(0xFF.toByte(), marker.toByte(), (length shr 8).toByte(), length.toByte()) + payload
    }
}

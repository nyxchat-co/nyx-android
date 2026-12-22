package com.nyx.nyxchat.data.attachments.crypto

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Hand-built ZIP local file headers (APPNOTE 4.3.7). Enough for anything that reads entry names;
 * nothing here deflates, and the CRC-32 and the time are zero, so the same entries always give
 * the same bytes.
 */
internal object TestZip {

    const val STORED = 0
    const val DEFLATED = 8

    /** General-purpose bit 3: the sizes follow the data, and the header holds zeros. */
    const val DATA_DESCRIPTOR = 0x0008

    val LOCAL_SIGNATURE = byteArrayOf(0x50, 0x4B, 0x03, 0x04)

    /**
     * One local file header for [name], followed by [data] as is. With [DATA_DESCRIPTOR] in
     * [flags] the header's sizes are zero and a data descriptor follows.
     */
    fun entry(
        name: String,
        data: ByteArray,
        method: Int = DEFLATED,
        flags: Int = 0,
        extra: ByteArray = ByteArray(0),
        compressedSize: Long = if (flags and DATA_DESCRIPTOR == 0) data.size.toLong() else 0L,
    ): ByteArray {
        val nameBytes = ascii(name)
        val header = ByteBuffer.allocate(30).order(ByteOrder.LITTLE_ENDIAN)
            .put(LOCAL_SIGNATURE)
            .putShort(20)
            .putShort(flags.toShort())
            .putShort(method.toShort())
            .putInt(0) // time and date
            .putInt(0) // CRC-32, unchecked here
            .putInt(compressedSize.toInt())
            .putInt(compressedSize.toInt())
            .putShort(nameBytes.size.toShort())
            .putShort(extra.size.toShort())
            .array()
        val descriptor = if (flags and DATA_DESCRIPTOR == 0) ByteArray(0) else byteArrayOf(0x50, 0x4B, 0x07, 0x08) + ByteArray(12)
        return header + nameBytes + extra + data + descriptor
    }

    /** Stand-in deflate output: never inflated, and it never holds a header signature. */
    fun deflated(size: Int) = ByteArray(size) { (it * 31 + 7).toByte() }

    fun ascii(text: String) = text.toByteArray(Charsets.ISO_8859_1)
}

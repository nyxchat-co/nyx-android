package com.nyx.nyxchat.data.attachments.media.video

import java.io.IOException

/** The H.264 byte stream layout, with a start code before each NAL unit, for the decoders that take that and not the MP4's length prefixes. */
object AnnexB {
    private val START_CODE = byteArrayOf(0, 0, 0, 1)

    /** An access unit delimiter: it ends the access unit before it, so a parser can hand that one over without waiting for the next. */
    val DELIMITER = byteArrayOf(0, 0, 0, 1, 0x09, 0xF0.toByte())

    private const val NAL_TYPE_MASK = 0x1F
    private const val FIRST_SLICE = 1
    private const val IDR_SLICE = 5

    /** The sequence and picture parameter sets of [config], each behind a start code. */
    fun parameterSets(config: DecodeConfig): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        for (set in config.sps + config.pps) {
            out.write(START_CODE)
            out.write(set)
        }
        return out.toByteArray()
    }

    /** [unit], NAL units with a [lengthSize] byte length each, as start codes. Throws [IOException] unless it is whole NAL units that fill it. */
    fun fromAvcc(unit: ByteArray, lengthSize: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream(unit.size + START_CODE.size)
        forEachNal(unit, lengthSize) { start, length ->
            out.write(START_CODE)
            out.write(unit, start, length)
        }
        return out.toByteArray()
    }

    /** Whether the first slice of [unit] is an IDR picture; false when it holds no slice. */
    fun startsWithIdr(unit: ByteArray, lengthSize: Int): Boolean {
        var found: Boolean? = null
        try {
            forEachNal(unit, lengthSize) { start, _ ->
                val type = unit[start].toInt() and NAL_TYPE_MASK
                if (found == null && type in FIRST_SLICE..IDR_SLICE) found = type == IDR_SLICE
            }
        } catch (e: IOException) {
            return false
        }
        return found == true
    }

    private inline fun forEachNal(unit: ByteArray, lengthSize: Int, each: (start: Int, length: Int) -> Unit) {
        var at = 0
        while (at < unit.size) {
            if (unit.size - at < lengthSize) throw IOException("An access unit that is not whole NAL units")
            var length = 0L
            for (i in 0 until lengthSize) length = (length shl 8) or (unit[at + i].toLong() and 0xFF)
            if (length == 0L || length > unit.size - at - lengthSize) throw IOException("An access unit that is not whole NAL units")
            each(at + lengthSize, length.toInt())
            at += lengthSize + length.toInt()
        }
    }
}

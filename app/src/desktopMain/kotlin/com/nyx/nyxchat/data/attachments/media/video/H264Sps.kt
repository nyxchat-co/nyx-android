package com.nyx.nyxchat.data.attachments.media.video

import java.io.IOException

/** The size a sequence parameter set gives its pictures, which is what a decoder allocates for, whatever a container says. */
internal object H264Sps {

    /** The width and height of the pictures [sps] (a NAL unit, header included) describes, as shown: coded in macroblocks, less the cropping. */
    fun shownSize(sps: ByteArray): Pair<Int, Int> {
        if (sps.size < FIXED_BYTES) throw IOException("A parameter set that is too short")
        val bits = Bits(unescaped(sps, FIXED_BYTES))
        val profile = sps[1].toInt() and 0xFF
        bits.unsigned()
        var chroma = 1
        if (profile in HIGH_PROFILES) {
            chroma = bits.unsigned()
            if (chroma !in 0..3) throw IOException("A chroma format that does not exist")
            if (chroma == 3) bits.bit()
            bits.unsigned()
            bits.unsigned()
            bits.bit()
            if (bits.bit() == 1) repeat(if (chroma != 3) 8 else 12) { list -> if (bits.bit() == 1) skipScalingList(bits, if (list < 6) 16 else 64) }
        }
        bits.unsigned()
        when (bits.unsigned()) {
            0 -> bits.unsigned()
            1 -> {
                bits.bit()
                bits.signed()
                bits.signed()
                val cycle = bits.unsigned()
                if (cycle > MAX_POC_CYCLE) throw IOException("A picture order cycle that is too long")
                repeat(cycle) { bits.signed() }
            }
        }
        bits.unsigned()
        bits.bit()
        val widthMbs = bits.unsigned() + 1
        val heightUnits = bits.unsigned() + 1
        val frameOnly = bits.bit() == 1
        if (!frameOnly) bits.bit()
        bits.bit()
        var width = widthMbs.toLong() * MACROBLOCK
        var height = heightUnits.toLong() * MACROBLOCK * if (frameOnly) 1 else 2
        if (bits.bit() == 1) {
            val unitX = if (chroma == 0 || chroma == 3) 1 else 2
            val unitY = (if (chroma == 1) 2 else 1) * if (frameOnly) 1 else 2
            width -= unitX.toLong() * (bits.unsigned() + bits.unsigned())
            height -= unitY.toLong() * (bits.unsigned() + bits.unsigned())
        }
        if (width !in 1..Int.MAX_VALUE || height !in 1..Int.MAX_VALUE) throw IOException("A picture size that does not exist")
        return width.toInt() to height.toInt()
    }

    private fun skipScalingList(bits: Bits, size: Int) {
        var last = 8
        var next = 8
        repeat(size) {
            if (next != 0) next = (last + bits.signed() + 256) % 256
            if (next != 0) last = next
        }
    }

    /** The bytes of [nal] from [from], without the 0x03 that follows two zeros. */
    private fun unescaped(nal: ByteArray, from: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream(nal.size)
        var zeros = 0
        for (i in from until nal.size) {
            val value = nal[i].toInt() and 0xFF
            if (zeros >= 2 && value == 3) {
                zeros = 0
                continue
            }
            zeros = if (value == 0) zeros + 1 else 0
            out.write(value)
        }
        return out.toByteArray()
    }

    private class Bits(private val data: ByteArray) {
        private var at = 0

        fun bit(): Int {
            if (at >= data.size * 8) throw IOException("A parameter set that ends early")
            val value = (data[at shr 3].toInt() shr (7 - (at and 7))) and 1
            at++
            return value
        }

        fun unsigned(): Int {
            var zeros = 0
            while (bit() == 0) if (++zeros > MAX_EXP_GOLOMB_ZEROS) throw IOException("A number that is too large")
            var value = 1L
            repeat(zeros) { value = (value shl 1) or bit().toLong() }
            return (value - 1).toInt()
        }

        fun signed(): Int {
            val value = unsigned()
            return if (value and 1 == 1) (value + 1) / 2 else -(value / 2)
        }
    }

    private const val FIXED_BYTES = 4
    private const val MACROBLOCK = 16
    private const val MAX_POC_CYCLE = 255
    private const val MAX_EXP_GOLOMB_ZEROS = 30
    private val HIGH_PROFILES = setOf(100, 110, 122, 244, 44, 83, 86, 118, 128, 138, 139, 134, 135)
}

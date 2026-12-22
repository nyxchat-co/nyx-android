package com.nyx.nyxchat.desktop.media

/** NV12, the layout the H.264 decoder of Windows hands back: a plane of luma and then one of interleaved blue and red chroma at half the size. */
internal object Nv12 {
    private const val HD_HEIGHT = 720

    /**
     * The picture at the top left of [nv12], [width] by [height], as 4 bytes a pixel in B, G, R, A order, brought to [outWidth] by
     * [outHeight] by taking the nearest pixel. A row of [nv12] is [stride] bytes and its luma plane [rows] rows tall, which is
     * where the chroma plane starts. Colours are limited range BT.709 from [HD_HEIGHT] rows up and BT.601 below, in integer
     * arithmetic. Throws [IllegalArgumentException] when [nv12] is too short for what it says.
     */
    fun toBgra(nv12: ByteArray, stride: Int, rows: Int, width: Int, height: Int, outWidth: Int = width, outHeight: Int = height): ByteArray {
        require(width in 1..stride && height in 1..rows && outWidth > 0 && outHeight > 0) { "Not a size NV12 can hold" }
        require(nv12.size.toLong() >= stride.toLong() * rows + stride.toLong() * ((rows + 1) / 2)) { "The picture is shorter than its size" }
        val wide = height >= HD_HEIGHT
        val vr = if (wide) 459 else 409
        val ug = if (wide) 55 else 100
        val vg = if (wide) 136 else 208
        val ub = if (wide) 541 else 516
        val chroma = stride * rows
        val out = ByteArray(outWidth * outHeight * 4)
        var at = 0
        for (row in 0 until outHeight) {
            val y = row * height / outHeight
            val luma = y * stride
            val pair = chroma + (y shr 1) * stride
            for (column in 0 until outWidth) {
                val x = column * width / outWidth
                val c = ((nv12[luma + x].toInt() and 0xFF) - 16).coerceAtLeast(0) * 298
                val u = (nv12[pair + (x and 1.inv())].toInt() and 0xFF) - 128
                val v = (nv12[pair + (x and 1.inv()) + 1].toInt() and 0xFF) - 128
                out[at] = ((c + ub * u + 128) shr 8).coerceIn(0, 255).toByte()
                out[at + 1] = ((c - ug * u - vg * v + 128) shr 8).coerceIn(0, 255).toByte()
                out[at + 2] = ((c + vr * v + 128) shr 8).coerceIn(0, 255).toByte()
                out[at + 3] = -1
                at += 4
            }
        }
        return out
    }
}

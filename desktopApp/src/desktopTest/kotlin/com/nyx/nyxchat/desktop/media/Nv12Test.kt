package com.nyx.nyxchat.desktop.media

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class Nv12Test {
    /** A 4 by 2 picture of one colour: luma [y], blue chroma [u], red chroma [v]; the stride is 6 and the luma plane 4 rows, as a decoder pads. */
    private fun flat(y: Int, u: Int, v: Int): ByteArray {
        val stride = 6
        val rows = 4
        val data = ByteArray(stride * rows + stride * rows / 2)
        for (row in 0 until rows) for (column in 0 until stride) data[row * stride + column] = y.toByte()
        for (row in 0 until rows / 2) for (pair in 0 until stride / 2) {
            data[stride * rows + row * stride + pair * 2] = u.toByte()
            data[stride * rows + row * stride + pair * 2 + 1] = v.toByte()
        }
        return data
    }

    private fun pixel(bgra: ByteArray, at: Int = 0) = bgra.copyOfRange(at * 4, at * 4 + 4).map { it.toInt() and 0xFF }

    @Test
    fun `limited range black, white and mid gray come out as such`() {
        assertEquals(listOf(0, 0, 0, 255), pixel(Nv12.toBgra(flat(16, 128, 128), 6, 4, 4, 2)))
        assertEquals(listOf(255, 255, 255, 255), pixel(Nv12.toBgra(flat(235, 128, 128), 6, 4, 4, 2)))
        val gray = pixel(Nv12.toBgra(flat(126, 128, 128), 6, 4, 4, 2))
        assertEquals(gray[0], gray[1])
        assertEquals(gray[1], gray[2])
        assertEquals(128, gray[0])
    }

    @Test
    fun `strong red chroma gives a red pixel in BGRA order`() {
        val pixel = pixel(Nv12.toBgra(flat(81, 90, 240), 6, 4, 4, 2))

        assertTrue("$pixel", pixel[2] > 200 && pixel[1] < 60 && pixel[0] < 60)
    }

    @Test
    fun `the picture is cropped from the padded surface and scaled by the nearest pixel`() {
        val source = flat(100, 128, 128)
        source[1] = 200.toByte()

        val whole = Nv12.toBgra(source, 6, 4, 4, 2)
        val half = Nv12.toBgra(source, 6, 4, 4, 2, 2, 1)

        assertEquals(4 * 2 * 4, whole.size)
        assertArrayEquals(whole.copyOfRange(0, 4), half.copyOfRange(0, 4))
        assertEquals(2 * 1 * 4, half.size)
    }

    @Test
    fun `a buffer shorter than its size is refused`() {
        assertThrows(IllegalArgumentException::class.java) { Nv12.toBgra(ByteArray(10), 6, 4, 4, 2) }
        assertThrows(IllegalArgumentException::class.java) { Nv12.toBgra(flat(16, 128, 128), 6, 4, 8, 2) }
    }
}

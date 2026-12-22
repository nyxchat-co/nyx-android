package com.nyx.nyxchat.ui.platform

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class RgbaFrameTest {
    // A 2 by 3 picture whose pixels are numbered 1..6 row by row, one byte of each four.
    private val picture = ByteArray(24).also { out -> (0 until 6).forEach { out[it * 4] = (it + 1).toByte() } }

    private fun numbers(rgba: ByteArray) = List(rgba.size / 4) { rgba[it * 4].toInt() }

    @Test
    fun `no turn hands back the same frame`() {
        assertSame(picture, RgbaFrame.rotate(picture, 2, 3, 0))
    }

    @Test
    fun `a quarter turn clockwise puts the left column on top`() {
        assertEquals(listOf(5, 3, 1, 6, 4, 2), numbers(RgbaFrame.rotate(picture, 2, 3, 90)))
    }

    @Test
    fun `a half turn reverses the pixels`() {
        assertEquals(listOf(6, 5, 4, 3, 2, 1), numbers(RgbaFrame.rotate(picture, 2, 3, 180)))
    }

    @Test
    fun `three quarters turn clockwise puts the right column on top`() {
        assertEquals(listOf(2, 4, 6, 1, 3, 5), numbers(RgbaFrame.rotate(picture, 2, 3, 270)))
    }
}

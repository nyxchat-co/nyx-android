package com.nyx.nyxchat.data.attachments.media.video

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class AnnexBTest {
    private val sps = byteArrayOf(0x67, 1, 2)
    private val pps = byteArrayOf(0x68, 3)
    private val start = byteArrayOf(0, 0, 0, 1)

    private fun nal(vararg bytes: Int, size: Int = 4) = ByteArray(size) { 0 }.also { it[size - 1] = bytes.size.toByte() } + bytes.map { it.toByte() }

    @Test
    fun `length prefixes become start codes`() {
        val unit = nal(0x65, 9, 9) + nal(0x41, 7)

        assertArrayEquals(start + byteArrayOf(0x65, 9, 9) + start + byteArrayOf(0x41, 7), AnnexB.fromAvcc(unit, 4))
    }

    @Test
    fun `a length size of two bytes is read as two`() {
        val unit = byteArrayOf(0, 2, 0x65, 1)

        assertArrayEquals(start + byteArrayOf(0x65, 1), AnnexB.fromAvcc(unit, 2))
    }

    @Test
    fun `a unit that is not whole NAL units is refused`() {
        assertThrows(IOException::class.java) { AnnexB.fromAvcc(byteArrayOf(0, 0, 0, 9, 1), 4) }
        assertThrows(IOException::class.java) { AnnexB.fromAvcc(byteArrayOf(0, 0, 0), 4) }
        assertThrows(IOException::class.java) { AnnexB.fromAvcc(byteArrayOf(0, 0, 0, 0), 4) }
    }

    @Test
    fun `the parameter sets of the configuration lead the stream`() {
        val config = DecodeConfig(listOf(sps), listOf(pps), 4, 16, 16, 16, null)

        assertArrayEquals(start + sps + start + pps, AnnexB.parameterSets(config))
    }

    @Test
    fun `the first slice says whether a unit starts at an IDR picture`() {
        assertTrue(AnnexB.startsWithIdr(nal(0x06, 1) + nal(0x65, 1), 4))
        assertFalse(AnnexB.startsWithIdr(nal(0x41, 1), 4))
        assertFalse(AnnexB.startsWithIdr(nal(0x06, 1), 4))
        assertFalse(AnnexB.startsWithIdr(byteArrayOf(0, 0, 0, 9), 4))
    }

    @Test
    fun `the access unit delimiter is a NAL of type 9`() {
        assertEquals(9, AnnexB.DELIMITER[4].toInt() and 0x1F)
    }
}

package com.nyx.nyxchat.data.wake

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.ByteBuffer

class WakeLogPageTest {

    private fun page(day: Int, first: Int, tags: List<Long>, reserved: Int = 0): ByteArray = ByteBuffer.allocate(16 + tags.size * 8)
        .putInt(day).putInt(first).putInt(tags.size).putInt(reserved).apply { tags.forEach(::putLong) }.array()

    @Test
    fun `a page reads its day, its first index and its tags`() {
        val parsed = WakeLogPage.parse(page(20_000, 5, listOf(1L, -2L, Long.MAX_VALUE)))!!

        assertEquals(20_000L, parsed.day)
        assertEquals(5L, parsed.firstIndex)
        assertEquals(8L, parsed.endIndex)
        assertEquals(listOf(1L, -2L, Long.MAX_VALUE), parsed.entries.toList())
    }

    @Test
    fun `an empty page is a page`() {
        assertEquals(0, WakeLogPage.parse(page(7, 0, emptyList()))!!.entries.size)
    }

    @Test
    fun `a short header, a reserved word that is not zero and a count that does not fit are no page`() {
        assertNull(WakeLogPage.parse(ByteArray(15)))
        assertNull(WakeLogPage.parse(page(1, 0, listOf(1L), reserved = 1)))
        assertNull(WakeLogPage.parse(page(1, 0, listOf(1L, 2L)).copyOf(16 + 8)))
        assertNull(WakeLogPage.parse(page(1, 0, listOf(1L)) + ByteArray(1)))
    }
}

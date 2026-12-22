package com.nyx.nyxchat.data.crypto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RawKeySpecTest {
    @Test
    fun `should spell the key as x, quote, 64 lowercase hex digits, quote and zero the input`() {
        val key = ByteArray(32) { it.toByte() }
        val expected = "x'" + (0 until 32).joinToString("") { "%02x".format(it) } + "'"

        val spec = rawKeySpec(key)

        assertEquals(67, spec.size)
        assertArrayEquals(expected.toByteArray(Charsets.US_ASCII), spec)
        assertTrue(key.all { it == 0.toByte() })
    }

    @Test
    fun `should refuse a key that is not 32 bytes`() {
        assertThrows(IllegalArgumentException::class.java) { rawKeySpec(ByteArray(31)) }
    }
}

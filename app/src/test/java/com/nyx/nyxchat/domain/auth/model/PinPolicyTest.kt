package com.nyx.nyxchat.domain.auth.model

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PinPolicyTest {
    @Test
    fun `exactly six digits are a PIN`() {
        assertTrue(PinPolicy.isValid("123456"))
        assertTrue(PinPolicy.isValid("000000"))
    }

    @Test
    fun `anything else is not`() {
        listOf("", "12345", "1234567", "12345a", "abcdef", "      ", "12 456", "12345\n", "١٢٣٤٥٦").forEach { pin ->
            assertFalse("$pin is no PIN", PinPolicy.isValid(pin))
        }
    }
}

package com.nyx.nyxchat.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * Unit tests for [MessageId], the `docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle" id rule the app shares with the
 * organisation gateway's `validate_message_id`: 1–128 printable ASCII characters, `!` through `~`.
 *
 * The gateway ACKs and drops, unread, a message whose id breaks the rule, and the app does the same
 * as a receiver. Both sides have to draw the line in the same place, so the boundaries are pinned
 * character by character.
 */
class MessageIdTest {

    // ids the rule admits

    @Test
    fun `should accept an id of a single printable ASCII character`() {
        assertTrue(MessageId.isValid("!"))
        assertTrue(MessageId.isValid("a"))
        assertTrue(MessageId.isValid("~"))
    }

    @Test
    fun `should accept an id of exactly 128 characters`() {
        assertTrue(MessageId.isValid("~".repeat(128)))
        assertTrue(MessageId.isValid("a".repeat(MessageId.MAX_CHARS)))
    }

    @Test
    fun `should accept every printable ASCII character`() {
        val everyPrintable = ('!'..'~').joinToString("")

        assertEquals(94, everyPrintable.length)
        assertTrue(MessageId.isValid(everyPrintable))
        ('!'..'~').forEach { char -> assertTrue("'$char' should be accepted", MessageId.isValid(char.toString())) }
    }

    @Test
    fun `should accept a UUID v4 as the app mints it`() {
        assertTrue(MessageId.isValid("3f2b8c1e-9d4a-4f6b-8a2c-1e5d7f9b0a3c"))
        repeat(SAMPLES) { assertTrue(MessageId.isValid(UUID.randomUUID().toString())) }
    }

    // ids the rule refuses

    @Test
    fun `should refuse an empty id`() {
        assertFalse(MessageId.isValid(""))
    }

    @Test
    fun `should refuse an id of 129 characters`() {
        assertFalse(MessageId.isValid("a".repeat(129)))
        assertFalse(MessageId.isValid("~".repeat(MessageId.MAX_CHARS + 1)))
    }

    @Test
    fun `should refuse an id carrying whitespace`() {
        for (id in listOf(" ", "has space", " lead", "trail ", "tab\t", "new\nline", "cr\r")) {
            assertFalse("'$id' should be refused", MessageId.isValid(id))
        }
    }

    @Test
    fun `should refuse an id carrying U+0000 or DEL`() {
        for (id in listOf("\u0000", "nul\u0000", "\u0000nul", "del\u007F", "\u007F")) {
            assertFalse(MessageId.isValid(id))
        }
    }

    @Test
    fun `should refuse an id carrying anything outside ASCII`() {
        for (id in listOf("ümlaut", "é", "🙂", "id🙂", "nb\u00A0sp", "zero\u200Bwidth", "中文", "\u0085")) {
            assertFalse("'$id' should be refused", MessageId.isValid(id))
        }
    }

    @Test
    fun `should refuse an otherwise valid id of 128 characters with one character outside the range`() {
        assertFalse(MessageId.isValid("a".repeat(127) + " "))
        assertFalse(MessageId.isValid("é" + "a".repeat(127)))
    }

    @Test
    fun `should draw the printable ASCII boundary where the gateway does`() {
        assertFalse(MessageId.isValid("\u001F"))
        assertFalse(MessageId.isValid(" "))
        assertTrue(MessageId.isValid("!"))
        assertTrue(MessageId.isValid("~"))
        assertFalse(MessageId.isValid("\u007F"))
    }

    @Test
    fun `should hold ids to the gateway's 128 characters`() {
        assertEquals(128, MessageId.MAX_CHARS)
    }

    private companion object {
        const val SAMPLES = 1_000
    }
}

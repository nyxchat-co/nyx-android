package com.nyx.nyxchat.data.navia

import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * Unit tests for [WireLimits] and for the shape of the ids the app mints, both held against
 * `docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle".
 *
 * The organisation gateway ACKs and drops, unread and with no receipt, a message whose text
 * carries U+0000 or whose `id` falls outside 1–128 printable ASCII characters. Either one loses
 * the message without a trace on the sending side, so the app's half of both rules is pinned here.
 * The id rule itself is [MessageId], pinned character by character in `MessageIdTest`; these tests
 * pin that every id the app mints passes it.
 */
class WireLimitsTest {

    // U+0000 in outgoing text

    @Test
    fun `should remove U+0000 wherever it sits in the text`() {
        assertEquals("ab", WireLimits.withoutNul("a\u0000b"))
        assertEquals("lead", WireLimits.withoutNul("\u0000lead"))
        assertEquals("trail", WireLimits.withoutNul("trail\u0000"))
        assertEquals("ab", WireLimits.withoutNul("\u0000a\u0000\u0000b\u0000"))
    }

    @Test
    fun `should leave nothing of text made of U+0000 alone`() {
        assertEquals("", WireLimits.withoutNul("\u0000\u0000\u0000"))
    }

    @Test
    fun `should return text without U+0000 unchanged`() {
        val text = "There is something you should know."

        assertSame(text, WireLimits.withoutNul(text))
        assertEquals("", WireLimits.withoutNul(""))
    }

    @Test
    fun `should keep every character other than U+0000`() {
        // Given every other C0 control, DEL, a C1 control, invisible format characters, a surrogate
        // pair, a combining mark and right-to-left script: the gateway stores all of them
        val others = (0x01..0x1F).map { it.toChar() }.joinToString("") +
            "\u007F\u0085\u00A0\u200B\u200F\u2028\uFEFF" +
            "🙂" +
            "e\u0301" +
            "中文 עברית"

        // Then removing U+0000 around and between them leaves them exactly as they were
        assertEquals(others, WireLimits.withoutNul(others))
        assertEquals(others, WireLimits.withoutNul("\u0000" + others + "\u0000"))
        assertEquals("🙂", WireLimits.withoutNul("\uD83D\u0000\uDE42"))
    }

    // message ids

    @Test
    fun `should mint chat message ids as 36-character UUID v4 strings inside the id limits`() {
        repeat(SAMPLES) {
            val id = Message.createTextMessage(conversationId = "conversation", senderId = "sender", content = "x").id

            assertEquals(UUID_CHARS, id.length)
            assertTrue(UUID_V4.matches(id))
            assertTrue(MessageId.isValid(id))
        }
    }

    @Test
    fun `should fit every UUID v4 the repositories mint inside the id limits`() {
        // The whistle open and close, the delivered receipt and the AUTH message all mint their id
        // with `UUID.randomUUID().toString()`
        repeat(SAMPLES) {
            val id = UUID.randomUUID().toString()

            assertEquals(UUID_CHARS, id.length)
            assertTrue(UUID_V4.matches(id))
            assertTrue(MessageId.isValid(id))
        }
    }

    private companion object {
        const val SAMPLES = 1_000
        const val UUID_CHARS = 36

        val UUID_V4 = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$")
    }

    @Test
    fun `should hold the largest whistle frame of the size ladder in the onion frame limit`() {
        // A whistle text of 16 000 four-byte characters, through the ratchet and the padding: 242 108 B
        // by the mediator's frame_budget test, 241 645 B by navia's frame_sizes test. Over 250 000 B the
        // limit would rise with the mediator's default (256 KiB) to 384 KiB.
        val largestWhistleFrame = 242_108

        assertEquals(256 * 1024, WireLimits.ONION_MAX_FRAME_BYTES)
        assertEquals(20_036, WireLimits.ONION_MAX_FRAME_BYTES - largestWhistleFrame)
        assertTrue("the largest whistle frame is over 250 000 B, so the limit and the mediator's default have to rise", largestWhistleFrame <= 250_000)
    }
}

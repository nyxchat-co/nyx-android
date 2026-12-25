package com.nyx.nyxchat.domain.model

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.domain.whistle.usecase.OpenWhistleUseCase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The composer text rules (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet"): U+0000 never counts as text, and a
 * whistle holds at most 16 000 UTF-16 units of it.
 *
 * Every chat text is also held to 192 KiB as the JSON string the body leaves as, which keeps its
 * frames under the app's 768 KiB frame budget (docs/protocols/attachments.md, "Limits"). The byte costs are
 * serde_json's escapes, since Navia writes the body with serde_json.
 */
class MessageTextTest {

    @Test
    fun `should remove U+0000 before trimming`() {
        assertEquals("hi", MessageText.sendable("\u0000 hi \u0000"))
        assertEquals("hi", MessageText.sendable("\u0000\n\thi"))
    }

    @Test
    fun `should leave nothing of U+0000 and whitespace`() {
        assertEquals("", MessageText.sendable("\u0000"))
        assertEquals("", MessageText.sendable("\u0000\u0000"))
        assertEquals("", MessageText.sendable("\u0000 \n\t\u0000"))
        assertEquals("", MessageText.sendable(""))
    }

    @Test
    fun `should keep every other character as typed`() {
        assertEquals("ab", MessageText.sendable("a\u0000b"))
        assertEquals("a b", MessageText.sendable("a\u0000 b"))
        assertEquals("\u0001", MessageText.withoutNul("\u0001"))
        assertEquals("zdravo 🙂 é", MessageText.withoutNul("zdravo 🙂 é"))
    }

    @Test
    fun `should hand back the same text when it holds no U+0000`() {
        val text = "nothing to strip"

        assertSame(text, MessageText.withoutNul(text))
    }

    @Test
    fun `should find text only where something besides U+0000 and whitespace was typed`() {
        val samples = listOf("", " ", "\u0000", "\u0000 \u0000", " \n\t", "a", "\u0000a\u0000", " 🙂 ", "\u0001")

        samples.forEach { typed ->
            assertEquals("hasText($typed)", MessageText.sendable(typed).isNotEmpty(), MessageText.hasText(typed))
        }
        assertFalse(MessageText.hasText("\u0000 \u0000"))
        assertTrue(MessageText.hasText("\u0000a"))
    }

    @Test
    fun `should measure the body that leaves, without U+0000`() {
        val samples = listOf("", "\u0000", "a\u0000b", "\u0000 hi \u0000", "zdravo")

        samples.forEach { content ->
            assertEquals(MessageText.withoutNul(content).length, MessageText.wireLength(content))
        }
        assertEquals(2, MessageText.wireLength("a\u0000b"))
    }

    @Test
    fun `should count the space a leading U+0000 keeps from trimming`() {
        // A chat message is trimmed as typed and loses its U+0000 only when packed, so the space
        // behind a leading U+0000 survives into the body. Measuring with sendable would miss it.
        val content = "\u0000 ${"x".repeat(MessageText.MAX_WHISTLE_TEXT_LENGTH)}".trim()

        assertEquals(MessageText.MAX_WHISTLE_TEXT_LENGTH + 1, MessageText.wireLength(content))
        assertEquals(MessageText.MAX_WHISTLE_TEXT_LENGTH, MessageText.sendable(content).length)
    }

    @Test
    fun `should count UTF-16 units, never fewer than the gateway's scalar values`() {
        val emoji = "🙂"

        assertEquals(1, emoji.codePointCount(0, emoji.length))
        assertEquals(2, MessageText.wireLength(emoji))
    }

    @Test
    fun `should hold whistle text to the gateway's 16 000`() {
        assertEquals(16_000, MessageText.MAX_WHISTLE_TEXT_LENGTH)
        assertEquals(MessageText.MAX_WHISTLE_TEXT_LENGTH, OpenWhistleUseCase.MAX_FIRST_MESSAGE_LENGTH)
    }

    // Chat text budget: the body as serde_json writes it

    @Test
    fun `should count a quote, a backslash and the five named control characters as two bytes each`() {
        // serde_json writes \" \\ \b \t \n \f \r
        listOf('"', '\\', '\b', '\t', '\n', '\u000C', '\r').forEach { char ->
            assertEquals("U+%04X".format(char.code), 2L, MessageText.wireBytes(char.toString()))
        }
    }

    @Test
    fun `should count any other control character as six bytes`() {
        // serde_json writes the rest of U+0001..U+001F as a backslash, u and four hex digits
        val named = setOf('\b', '\t', '\n', '\u000C', '\r')
        ('\u0001'..'\u001F').filterNot { it in named }.forEach { char ->
            assertEquals("U+%04X".format(char.code), 6L, MessageText.wireBytes(char.toString()))
        }
    }

    @Test
    fun `should count U+0000 as nothing`() {
        // The repository removes it before the body is packed
        assertEquals(0L, MessageText.wireBytes("\u0000"))
        assertEquals(2L, MessageText.wireBytes("a\u0000b"))
    }

    @Test
    fun `should count a slash and U+007F as one byte`() {
        assertEquals(1L, MessageText.wireBytes("/"))
        assertEquals(1L, MessageText.wireBytes("\u007F"))
        assertEquals(1L, MessageText.wireBytes(" "))
    }

    @Test
    fun `should count two-, three- and four-byte characters by their UTF-8 length`() {
        assertEquals(2L, MessageText.wireBytes("é"))
        assertEquals(2L, MessageText.wireBytes("\u07FF"))
        assertEquals(3L, MessageText.wireBytes("\u0800"))
        assertEquals(3L, MessageText.wireBytes("€"))
        assertEquals(3L, MessageText.wireBytes("\uFFFF"))
        assertEquals(4L, MessageText.wireBytes("🙂"))

        val text = "zdravo é € 🙂 ж 中"
        assertEquals(text.toByteArray(Charsets.UTF_8).size.toLong(), MessageText.wireBytes(text))
    }

    @Test
    fun `should count an unpaired surrogate as three bytes`() {
        // At most the replacement character U+FFFD it can be encoded as
        assertEquals(3L, MessageText.wireBytes("\uD83D"))
        assertEquals(3L, MessageText.wireBytes("\uDE42"))
        assertEquals(4L, MessageText.wireBytes("a\uD83D"))
        assertEquals(6L, MessageText.wireBytes("\uDE42\uD83D"))
    }

    @Test
    fun `should accept a text of exactly MAX_CHAT_TEXT_BYTES and refuse one byte more`() {
        val atBudget = "x".repeat(MessageText.MAX_CHAT_TEXT_BYTES)

        assertEquals(MessageText.MAX_CHAT_TEXT_BYTES.toLong(), MessageText.wireBytes(atBudget))
        assertFalse(MessageText.isOverChatBudget(atBudget))
        assertTrue(MessageText.isOverChatBudget(atBudget + "x"))
        assertTrue(MessageText.isOverChatBudget("x".repeat(MessageText.MAX_CHAT_TEXT_BYTES - 1) + "\""))
    }

    @Test
    fun `should refuse a text of newlines that fits by characters but not by bytes`() {
        val overBudget = "\n".repeat(MessageText.MAX_CHAT_TEXT_BYTES / 2 + 1)

        assertTrue(overBudget.length < MessageText.MAX_CHAT_TEXT_BYTES)
        assertTrue(MessageText.isOverChatBudget(overBudget))
        assertFalse(MessageText.isOverChatBudget("\n".repeat(MessageText.MAX_CHAT_TEXT_BYTES / 2)))
    }

    @Test
    fun `should accept 32 768 six-byte control characters and refuse 32 769`() {
        // Six bytes is the most one UTF-16 unit takes, so 32 768 of them are exactly the budget
        val atBudget = "\u0001".repeat(MessageText.MAX_CHAT_TEXT_BYTES / 6)

        assertEquals(32_768, atBudget.length)
        assertEquals(MessageText.MAX_CHAT_TEXT_BYTES.toLong(), MessageText.wireBytes(atBudget))
        assertFalse(MessageText.isOverChatBudget(atBudget))
        assertTrue(MessageText.isOverChatBudget(atBudget + "\u0001"))
    }

    @Test
    fun `should leave U+0000 out of the chat budget`() {
        assertFalse(MessageText.isOverChatBudget("x".repeat(MessageText.MAX_CHAT_TEXT_BYTES) + "\u0000".repeat(10)))
    }

    @Test
    fun `should take a received text at the budget, U+0000 counted, and a JSON one that grew by a quarter`() {
        val max = MessageText.MAX_CHAT_TEXT_BYTES
        val cases = listOf(
            "x".repeat(max) to false,
            "x".repeat(max + 1) to true,
            "\u0000".repeat(max + 1) to true,
            "[" + "1".repeat(max * 5 / 4 - 1) to false,
            " [" + "1".repeat(max * 5 / 4) to true,
        )

        cases.forEachIndexed { index, (text, over) -> assertEquals("case $index", over, MessageText.isOverReceivedBudget(text)) }
    }

    @Test
    fun `should hold any whistle text far inside the chat budget`() {
        val worstWhistle = "\u0001".repeat(MessageText.MAX_WHISTLE_TEXT_LENGTH)

        assertEquals(96_000L, MessageText.wireBytes(worstWhistle))
        assertFalse(MessageText.isOverChatBudget(worstWhistle))
    }

    @Test
    fun `should keep a text at the chat budget under the frame budget`() {
        // A frame between DIDs the app mints is about body × 64/27 + 12 840 bytes: the body is
        // base64url-encoded three times, and the mediator's tests/frame_budget.rs packs a text of
        // 1 048 576 bytes to 2 498 350 and one of 64 000 bytes to 164 547. 13 000 rounds the fixed
        // part up. A text Navia re-serialises as JSON leaves at up to 5/4 of its size (the mediator
        // DEPLOYMENT.md, "Clients that cap what they read"). Raising either constant without the
        // other fails here.
        val body = (MessageText.MAX_CHAT_TEXT_BYTES.toLong() * 5 + 3) / 4
        val frame = (body * 64 + 26) / 27 + 13_000

        assertEquals(786_432, AppConstants.WebSocket.MAX_FRAME_BYTES)
        assertTrue("a frame of $frame bytes", frame < AppConstants.WebSocket.MAX_FRAME_BYTES)
    }
}

package com.nyx.nyxchat.ui.chat

import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatSearchTest {

    @Test
    fun `matches ignore case and diacritics in both directions`() {
        assertTrue(ChatSearch.matches("Caf\u00E9 M\u00FCnster", "CAFE"))
        assertTrue(ChatSearch.matches("cafe", "caf\u00E9"))
        assertTrue(ChatSearch.matches("\u0160kola", "skola"))
        assertFalse(ChatSearch.matches("hello", "world"))
        assertFalse(ChatSearch.matches("hello", ""))
    }

    @Test
    fun `ranges point at the original characters, accents included`() {
        val ranges = ChatSearch.matchRanges("Un caf\u00E9, un CAF\u00C9", "cafe")

        assertEquals(listOf(3..6, 12..15), ranges)
    }

    @Test
    fun `ranges of a decomposed accent cover the base letter and its mark`() {
        // "e" + U+0301 is two chars in the original but one letter
        assertEquals(listOf(0..4), ChatSearch.matchRanges("cafe\u0301!", "cafe"))
    }

    @Test
    fun `ranges after an emoji are offset by its two chars`() {
        assertEquals(listOf(3..6), ChatSearch.matchRanges("\uD83D\uDC4D caf\u00E9", "cafe"))
    }

    @Test
    fun `Hangul syllables are never taken apart`() {
        assertFalse(ChatSearch.matches("\uD55C", "\uD558")) // \uD55C does not contain \uD558
        assertTrue(ChatSearch.matches("\uD55C\uAD6D\uC5B4", "\uD55C\uAD6D"))
        assertEquals(listOf(0..1), ChatSearch.matchRanges("\uD55C\uAD6D\uC5B4", "\uD55C\uAD6D"))
        assertTrue(ChatSearch.matchRanges("\uD55C", "\uD558").isEmpty())
    }

    @Test
    fun `kana keep their dakuten`() {
        assertFalse(ChatSearch.matches("\u304B\u304E", "\u304B\u304D")) // かぎ is not かき
        assertTrue(ChatSearch.matches("\u304B\u304D", "\u304B\u304D"))
        assertFalse(ChatSearch.matches("\u30D1\u30D1", "\u30CF\u30CF")) // パパ is not ハハ
        assertFalse(ChatSearch.matches("\u304C", "\u304B")) // が is not か
    }

    @Test
    fun `stroked letters fold to their base letter`() {
        assertTrue(ChatSearch.matches("\u0110or\u0111e", "dorde"))
        assertTrue(ChatSearch.matches("\u0141\u00F3d\u017A", "lodz"))
        assertTrue(ChatSearch.matches("K\u00F8benhavn", "kobenhavn"))
    }

    @Test
    fun `a trailing space in the query is ignored`() {
        assertTrue(ChatSearch.matches("hello world", "hello "))
        assertEquals(listOf(0..4), ChatSearch.matchRanges("hello world", "hello "))
    }

    @Test
    fun `equal timestamps are listed in the reverse of the screen order`() {
        fun message(id: String) = Message(
            id = id,
            conversationId = "c",
            senderId = "s",
            content = "x",
            timestamp = 1000,
            status = MessageStatus.DELIVERED,
            type = MessageType.TEXT,
        )
        // The screen sorts stably by time and draws newest first, which reads the list backwards
        assertEquals(listOf("c", "b", "a"), ChatSearch.findMatchingIds(listOf(message("a"), message("b"), message("c")), "x"))
    }
}

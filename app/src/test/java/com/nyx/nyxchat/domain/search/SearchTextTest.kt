package com.nyx.nyxchat.domain.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchTextTest {

    @Test
    fun `matches by case, diacritics and trimmed spaces`() {
        listOf(
            Triple("Saša", "sasa", true),
            Triple("sasa", "SAŠA", true),
            Triple("Đorđe Petrović", "dorde petrovic", true),
            Triple("Šta radiš", "  sta  ", true),
            Triple("Šta radiš", "sta radis ", true),
            Triple("Café", "CAFE", true),
            Triple("Saša", "sasha", false),
            Triple("Saša", "", false),
            Triple("Saša", "   ", false),
            Triple("", "sasa", false),
            Triple("50% off_", "%", true),
            Triple("plain", "%", false),
        ).forEach { (text, query, expected) ->
            assertEquals("'$text' with '$query'", expected, SearchText.matches(text, query))
        }
    }

    @Test
    fun `a matcher built once answers like matches, and a blank one finds nothing`() {
        val matches = SearchText.matcherFor(" sasa ")

        assertTrue(matches("Saša Marković"))
        assertFalse(matches("Marko"))
        assertFalse(SearchText.matcherFor("  ")("anything"))
    }

    @Test
    fun `ranges stay on the original string after a diacritic and an emoji`() {
        val text = "Šta 😀 Saša i saša"

        val ranges = SearchText.matchRanges(text, "sasa")

        assertEquals(listOf("Saša", "saša"), ranges.map { text.substring(it.first, it.last + 1) })
    }

    @Test
    fun `a combining mark stays inside its range and a surrogate pair is never cut`() {
        val decomposed = "Saša"
        val range = SearchText.matchRanges(decomposed, "sasa").single()
        assertEquals(0, range.first)
        assertEquals(decomposed.length - 1, range.last)

        val emoji = "😀😀"
        assertTrue(SearchText.matchRanges(emoji, "😀").all { it.first % 2 == 0 && (it.last + 1) % 2 == 0 })
    }

    @Test
    fun `odd input never throws and never points past the text`() {
        listOf("", "́", "\uD83D", "\uDE00x", "đđđ", "a".repeat(5_000)).forEach { text ->
            listOf("a", "́", "\uD83D", "d", "đ").forEach { query ->
                SearchText.matchRanges(text, query).forEach { assertTrue(it.first >= 0 && it.last < text.length) }
            }
        }
    }
}

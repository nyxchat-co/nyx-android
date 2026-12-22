package com.nyx.nyxchat.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DisplayNameSanitizerTest {

    @Test
    fun `an ordinary name stays as it is`() {
        assertEquals("Jane Doe", DisplayNameSanitizer.sanitize("Jane Doe"))
        assertEquals("Богдан 日本語", DisplayNameSanitizer.sanitize("Богдан 日本語"))
    }

    @Test
    fun `control, format, line and paragraph separators are stripped`() {
        // Cc: NUL, ESC, DEL; Cf: zero-width space, bidi overrides and isolates; Zl, Zp
        val raw = "A\u0000B\u001BC\u007FD​E‪F‮G⁦H⁩I J K"
        assertEquals("ABCDEFGHIJK", DisplayNameSanitizer.sanitize(raw))
    }

    @Test
    fun `whitespace collapses to single spaces and the ends are trimmed`() {
        assertEquals("a b c", DisplayNameSanitizer.sanitize("  a \t\n b  c  "))
        assertEquals("", DisplayNameSanitizer.sanitize(" \n\t ‮ "))
    }

    @Test
    fun `a name is cut to 64 code points`() {
        assertEquals("N".repeat(64), DisplayNameSanitizer.sanitize("N".repeat(200)))
        assertEquals("N".repeat(64), DisplayNameSanitizer.sanitize("N".repeat(64)))
    }

    @Test
    fun `the cut never splits a surrogate pair`() {
        val emoji = "😀"
        val cut = DisplayNameSanitizer.sanitize("a".repeat(63) + emoji + "tail")

        assertEquals("a".repeat(63) + emoji, cut)
        assertEquals(64, cut.codePointCount(0, cut.length))
        assertTrue(!Character.isHighSurrogate(cut.last()))

        val allEmoji = DisplayNameSanitizer.sanitize(emoji.repeat(100))
        assertEquals(64, allEmoji.codePointCount(0, allEmoji.length))
        assertEquals(128, allEmoji.length)
    }

    @Test
    fun `stripped characters do not count toward the limit`() {
        assertEquals("N".repeat(64), DisplayNameSanitizer.sanitize("‮".repeat(100) + "N".repeat(100)))
    }

    @Test
    fun `a lone surrogate is stripped and a pair is kept`() {
        assertEquals("ab😀", DisplayNameSanitizer.sanitize("a\uD83Db\uDE00😀"))
    }

    @Test
    fun `a cut by code points never splits a pair`() {
        assertEquals("a😀", DisplayNameSanitizer.cut("a😀😀", 2))
        assertEquals("ab", DisplayNameSanitizer.cut("ab", 5))
    }
}

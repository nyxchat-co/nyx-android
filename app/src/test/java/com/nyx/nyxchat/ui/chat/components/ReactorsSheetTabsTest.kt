package com.nyx.nyxchat.ui.chat.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The tabs of the who-reacted sheet. */
class ReactorsSheetTabsTest {

    private val lines = listOf(
        ReactorLine("Mara", "❤️", own = false),
        ReactorLine("You", "👍", own = true),
        ReactorLine("Ivo", "👍", own = false),
        ReactorLine("Lena", "🙏", own = false),
    )

    @Test
    fun `should start with all, then an emoji tab each, the most held first`() {
        val tabs = reactorTabsOf(lines)

        assertEquals(listOf(null, "👍", "❤️", "🙏"), tabs.map { it.emoji })
        assertEquals(listOf(4, 2, 1, 1), tabs.map { it.lines.size })
    }

    @Test
    fun `should list the reactors of an emoji on its tab and all of them on all`() {
        val tabs = reactorTabsOf(lines)

        assertEquals(lines, tabs.first().lines)
        assertEquals(listOf("You", "Ivo"), tabs.single { it.emoji == "👍" }.lines.map { it.name })
    }

    @Test
    fun `should mark only our own line as removable`() {
        val own = reactorTabsOf(lines).first().lines.filter { it.own }

        assertEquals(listOf("You"), own.map { it.name })
        assertTrue(reactorTabsOf(emptyList()).single().lines.isEmpty())
    }
}

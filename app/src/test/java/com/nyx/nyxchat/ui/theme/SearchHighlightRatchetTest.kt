package com.nyx.nyxchat.ui.theme

import com.nyx.nyxchat.architecture.LayerSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Every search mark is [SearchHighlight]: content colour, semibold, a faint wash of that colour.
 * The sources keep no second mark style, no accent or purple in it, and the caret and selection
 * handles of every field take the content colour too.
 */
class SearchHighlightRatchetTest {

    @Test
    fun `no span outside SearchHighlight paints a background`() {
        val offenders = sources().filter { it.name != "SearchHighlight.kt" }
            .filter { SPAN_BACKGROUND.containsMatchIn(code(it)) }
            .map { it.name }

        assertEquals("a span with its own background; use SearchHighlight:\n" + offenders.joinToString("\n"), emptyList<String>(), offenders)
    }

    @Test
    fun `the screens that mark a match go through SearchHighlight`() {
        val missing = MARKING_FILES.filterNot { name -> code(sources().first { it.name == name }).contains("SearchHighlight") }

        assertEquals("these files mark matches by hand:\n" + missing.joinToString("\n"), emptyList<String>(), missing)
    }

    @Test
    fun `the mark is built from the content colour alone`() {
        val mark = code(sources().first { it.name == "SearchHighlight.kt" })

        listOf("Color(0x", "accent", "Brush", "MaterialTheme", "primary").forEach { forbidden ->
            assertTrue("SearchHighlight spells $forbidden", !mark.contains(forbidden, ignoreCase = true))
        }
        assertTrue("the mark is not semibold", mark.contains("FontWeight.SemiBold"))
    }

    @Test
    fun `the palette has no highlight colour to mark with`() {
        val colors = code(sources().first { it.name == "NyxColors.kt" })

        assertTrue(!Regex("""val\s+(on)?[Hh]ighlight\b""").containsMatchIn(colors))
    }

    @Test
    fun `selection handles and the selected run take the content colour`() {
        val theme = code(sources().first { it.name == "Theme.kt" })

        assertTrue(theme.contains("LocalTextSelectionColors provides"))
        assertTrue(Regex("""handleColor\s*=\s*nyxColors\.content""").containsMatchIn(theme))
        assertTrue(Regex("""backgroundColor\s*=\s*nyxColors\.content""").containsMatchIn(theme))
    }

    @Test
    fun `the scan sees a hand-made mark`() {
        assertTrue(SPAN_BACKGROUND.containsMatchIn("SpanStyle(color = x, background = Color.Red)"))
        assertTrue(!SPAN_BACKGROUND.containsMatchIn("SpanStyle(textDecoration = TextDecoration.Underline)"))
    }

    private fun sources(): List<File> = LayerSources.sources("").asSequence().filter { it.isFile && it.extension == "kt" }.toList()

    private fun code(file: File): String = file.readText()
        .replace(Regex("/\\*[\\s\\S]*?\\*/"), "")
        .replace(Regex("//[^\\n]*"), "")

    private companion object {
        val SPAN_BACKGROUND = Regex("""SpanStyle\([^)]{0,200}?background\s*=""")
        val MARKING_FILES = listOf("HighlightedText.kt", "MessageItem.kt", "MessageSearchResultItem.kt")
    }
}

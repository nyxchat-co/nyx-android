package com.nyx.nyxchat.ui.chat.components

import com.nyx.nyxchat.architecture.LayerSources
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The quote of a reply, in the bubble and above the composer, and the contact search that marks its
 * matches, are drawn in the colours of the text around them and of the theme, never in the accent
 * (`colorScheme.primary`, the violet that reads as purple) or in a colour of their own.
 */
class ReplyColoursTest {

    @Test
    fun `should draw the quote, the reply bar, the link bar and the contact search in no accent or hard-coded colour`() {
        val offenders = FILES.flatMap { path ->
            val source = LayerSources.file("ui/$path").readText()
            LayerSources.scan(source, ACCENT_OR_LITERAL).map { "$path:${it.line} ${it.name}" }
        }

        assertEquals("accent or literal colours:\n" + offenders.joinToString("\n"), emptyList<String>(), offenders)
    }

    private companion object {
        val FILES = listOf(
            "chat/components/QuoteBlock.kt",
            "chat/components/ReplyBar.kt",
            "chat/components/ComposerLinkPreview.kt",
            "components/PeopleSearchResult.kt",
        )
        val ACCENT_OR_LITERAL = Regex("""colorScheme\.primary|NyxViolet|Color\(0x[0-9A-Fa-f]+\)|Color\.White\b""")
    }
}

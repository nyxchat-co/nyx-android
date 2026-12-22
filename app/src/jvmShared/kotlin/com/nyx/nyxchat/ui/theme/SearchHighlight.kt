package com.nyx.nyxchat.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight

/**
 * How a search marks the text it found, on every screen: the run in the content colour at
 * semibold weight over a faint wash of that same colour. No accent, so a mark reads the same on a
 * glass row, a bubble and the accent-filled own bubble, where [content] is the colour that text
 * already has there.
 */
object SearchHighlight {

    private const val MATCH_ALPHA = 0.14f

    /** The match the list is parked on, a step stronger than the rest. */
    private const val CURRENT_ALPHA = 0.28f

    fun style(content: Color, current: Boolean = false): SpanStyle = SpanStyle(
        color = content.copy(alpha = 1f),
        fontWeight = FontWeight.SemiBold,
        background = content.copy(alpha = if (current) CURRENT_ALPHA else MATCH_ALPHA),
    )

    /** [text] with each of [ranges] (start to end, both inclusive, as the matcher gives them) marked. */
    fun mark(text: String, ranges: List<IntRange>, content: Color, current: Boolean = false): AnnotatedString = buildAnnotatedString {
        append(text)
        val mark = style(content, current)
        ranges.forEach { range ->
            val start = range.first.coerceIn(0, text.length)
            val end = (range.last + 1).coerceIn(start, text.length)
            if (end > start) addStyle(mark, start, end)
        }
    }
}

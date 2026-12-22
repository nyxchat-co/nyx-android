package com.nyx.nyxchat.ui.components

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.domain.search.SearchText
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.SearchHighlight

/**
 * [text] with every run that [searchQuery] matches marked by [SearchHighlight]. The runs are the
 * ones [SearchText] finds, so a row is marked exactly where the list found it, accents included.
 * With no query the text keeps the ambient content colour and [color] goes unused, as it always has.
 */
@Composable
fun HighlightedText(
    text: String,
    searchQuery: String,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = 16.sp,
    fontFamily: FontFamily? = null,
    fontWeight: FontWeight = FontWeight.Normal,
    color: Color = NyxTheme.colors.content,
    letterSpacing: TextUnit = TextUnit.Unspecified,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
) {
    val mark = NyxTheme.colors.content
    val marked = remember(text, searchQuery, mark) {
        SearchHighlight.mark(text, SearchText.matchRanges(text, searchQuery), mark)
    }
    Text(
        text = marked,
        modifier = modifier,
        color = if (searchQuery.isBlank()) Color.Unspecified else color,
        fontSize = fontSize,
        fontFamily = fontFamily,
        fontWeight = fontWeight,
        letterSpacing = letterSpacing,
        maxLines = maxLines,
        overflow = overflow,
    )
}

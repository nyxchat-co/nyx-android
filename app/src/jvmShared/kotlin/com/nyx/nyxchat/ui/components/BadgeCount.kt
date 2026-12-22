package com.nyx.nyxchat.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.NyxTheme

/**
 * Reusable badge count component with simplified glass effect.
 * Used for unread message counts in chat items and navigation bar.
 *
 * The visible text truncates at "9+", so the badge carries its own spoken description built
 * from the real [count] — a screen reader should hear "142 unread messages", not "9 plus".
 */
@Composable
fun BadgeCount(
    count: Int,
    modifier: Modifier = Modifier,
    contentDescription: String = pluralStringResource(R.plurals.unread_messages_count, count, count),
) = GlassBadge(if (count > 9) "9+" else count.toString(), count < 10, contentDescription, modifier)

/** The `@` that stands before an unread count when one of the unread messages mentions us. */
@Composable
fun MentionMark(contentDescription: String, modifier: Modifier = Modifier) = GlassBadge("@", true, contentDescription, modifier)

@Composable
private fun GlassBadge(text: String, isSingleDigit: Boolean, contentDescription: String, modifier: Modifier) {
    val shape = if (isSingleDigit) CircleShape else RoundedCornerShape(50.dp)

    // Glass container with simplified approach like GlassButton
    Box(
        modifier = modifier
            // Replaces the nested Text's own semantics, so the count is announced once and in
            // full rather than as the truncated "9+".
            .clearAndSetSemantics { this.contentDescription = contentDescription }
            .glassRing(shape)
            .padding(3.dp),
        contentAlignment = Alignment.Center,
    ) {
        // White badge content
        Box(
            modifier = Modifier
                .height(14.dp)
                .widthIn(min = 14.dp)
                .background(NyxTheme.colors.content, shape)
                .padding(horizontal = if (isSingleDigit) 0.dp else 3.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = text,
                fontSize = 11.sp,
                fontFamily = BricolageGrotesque,
                fontWeight = FontWeight.Normal,
                color = NyxTheme.colors.onContent,
                textAlign = TextAlign.Center,
                lineHeight = 11.sp,
            )
        }
    }
}

package com.nyx.nyxchat.ui.chat.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.model.ReplyKind
import com.nyx.nyxchat.ui.chat.QuoteUi
import com.nyx.nyxchat.ui.icons.NyxGlyph
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.Dimensions

/**
 * What a reply quotes, at the top of its bubble: who said it, and a line or two of what they said.
 *
 * Media shows its kind as an icon and a label, with the caption after it when it has one. An
 * original that was deleted is not stored, and the block says it is unavailable.
 * A message whose original is not stored here still shows the snippet the sender attached; a tap
 * jumps to the original only when it is stored ([QuoteUi.available]), in the window or older, and does nothing otherwise.
 *
 * Drawn in [onBubble], the colour the bubble's own text is in, so it reads on the accent bubble and
 * on the glass one alike. The bar is [onBubble] itself, not a translucent tint of it: over the
 * accent bubble a faded bar takes the bubble's blue and the quote reads as tinted.
 *
 * @param author who sent the original, already resolved to a name ("You" for our own).
 * @param onBubble the colour of the bubble's text; the bar, the fill and the text derive from it.
 * @param onClick the quote was tapped on an original that is stored.
 */
@Composable
internal fun QuoteBlock(
    quote: QuoteUi,
    author: String,
    onBubble: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    bubbleFill: Color = Color.Unspecified,
) {
    // Square where the bar is, so the fill runs straight into it
    val shape = RoundedCornerShape(topEnd = Dimensions.cornerRadiusMedium, bottomEnd = Dimensions.cornerRadiusMedium)
    val textColor = MessageItemDefaults.dimmedText(onBubble, quoteFill(onBubble, bubbleFill))
    Row(
        modifier = modifier
            .background(onBubble.copy(alpha = QuoteBlockDefaults.FILL_ALPHA), shape)
            .then(if (quote.available) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .height(IntrinsicSize.Min),
    ) {
        Box(
            modifier = Modifier
                .fillMaxHeight()
                .width(QuoteBlockDefaults.BarWidth)
                .background(onBubble),
        )
        Column(
            modifier = Modifier.padding(horizontal = Dimensions.spacingSmall, vertical = Dimensions.spacingXSmall),
            verticalArrangement = Arrangement.spacedBy(Dimensions.messageRowSpacing / 2),
        ) {
            Text(
                text = author,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = onBubble,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            QuotedContent(kind = quote.kind, text = quote.text, color = textColor, maxLines = 2)
        }
    }
}

/** The quote's own fill as the opaque colour it looks like over [bubbleFill]; unspecified without one. */
internal fun quoteFill(onBubble: Color, bubbleFill: Color): Color = if (bubbleFill.isSpecified) onBubble.copy(alpha = QuoteBlockDefaults.FILL_ALPHA).compositeOver(bubbleFill) else Color.Unspecified

/**
 * The quoted message's kind and text, shared by the block in a bubble and the bar above the
 * composer. Text is clamped to [maxLines]; a message with nothing to show says its original is
 * unavailable.
 */
@Composable
internal fun QuotedContent(
    kind: ReplyKind,
    text: String?,
    color: Color,
    maxLines: Int,
    modifier: Modifier = Modifier,
) {
    val label = kindLabel(kind)
    val unavailable = text == null && label == null
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(Dimensions.messageRowSpacing),
    ) {
        kindIcon(kind)?.let { icon ->
            NyxIcon(
                glyph = icon,
                // The label next to it names the kind
                contentDescription = null,
                tint = color,
                modifier = Modifier.size(QuoteBlockDefaults.IconSize),
            )
        }
        Text(
            text = when {
                unavailable -> stringResource(R.string.chat_quote_unavailable)
                text == null -> label.orEmpty()
                label == null -> text
                else -> "$label: $text"
            },
            style = MaterialTheme.typography.bodySmall,
            color = color,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun kindLabel(kind: ReplyKind): String? = when (kind) {
    ReplyKind.TEXT -> null
    ReplyKind.IMAGE -> stringResource(R.string.chat_quote_image)
    ReplyKind.VOICE -> stringResource(R.string.chat_quote_voice)
    ReplyKind.FILE -> stringResource(R.string.chat_quote_file)
}

private fun kindIcon(kind: ReplyKind): NyxGlyph? = when (kind) {
    ReplyKind.TEXT -> null
    ReplyKind.IMAGE -> NyxIcons.Photo
    ReplyKind.VOICE -> NyxIcons.Microphone
    ReplyKind.FILE -> NyxIcons.FileDescription
}

internal object QuoteBlockDefaults {
    /** Fill of the block on the bubble: a tint of the bubble's own text colour, so it follows the theme. */
    const val FILL_ALPHA = 0.12f

    val BarWidth = 3.dp
    val IconSize = 14.dp
}

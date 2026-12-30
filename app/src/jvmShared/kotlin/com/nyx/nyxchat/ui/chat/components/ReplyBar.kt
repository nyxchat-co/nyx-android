package com.nyx.nyxchat.ui.chat.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.model.ReplyTo
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.Dimensions

/**
 * The message the next text replies to, above the composer's field, with an X to drop it.
 *
 * The caller puts it on the composer's glass and measures it into the list's bottom padding; this
 * draws only the content, so it sits on whichever surface it is given. The bar and the author are
 * in the text colour of the surface, as the quote in the bubble is, not in the accent.
 *
 * @param author who sent the quoted message, already resolved ("You" for our own).
 * @param onCancel the X.
 */
@Composable
internal fun ReplyBar(
    replyTo: ReplyTo,
    author: String,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val onSurface = MaterialTheme.colorScheme.onSurface
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .padding(start = Dimensions.spacingMedium),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        QuoteMark()
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = Dimensions.spacingSmall, vertical = Dimensions.spacingSmall),
            verticalArrangement = Arrangement.spacedBy(Dimensions.messageRowSpacing / 2),
        ) {
            Text(
                text = author,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            QuotedContent(
                kind = replyTo.kind,
                text = replyTo.text,
                color = onSurface.copy(alpha = MessageItemDefaults.BODY_ALPHA),
                maxLines = 1,
            )
        }
        IconButton(onClick = onCancel, modifier = Modifier.size(Dimensions.minTouchTarget)) {
            NyxIcon(
                glyph = NyxIcons.X,
                contentDescription = stringResource(R.string.chat_reply_cancel),
                tint = onSurface,
                modifier = Modifier.size(Dimensions.iconSizeMedium),
            )
        }
    }
}

/** The line down the start of a bar above the composer's field, in the text colour. */
@Composable
internal fun QuoteMark() {
    Box(
        modifier = Modifier
            .padding(vertical = Dimensions.spacingSmall)
            .fillMaxHeight()
            .width(QuoteBlockDefaults.BarWidth)
            .background(MaterialTheme.colorScheme.onSurface),
    )
}

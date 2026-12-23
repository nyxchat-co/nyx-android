package com.nyx.nyxchat.ui.chat.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.model.LinkPreviewImageRef
import com.nyx.nyxchat.ui.chat.LinkPreviewUi
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.Dimensions

/**
 * The preview of a link under a message's text: the page's picture, its title and description in
 * two lines each, and its host.
 *
 * The picture is asked from Coil by [messageId] alone, so its bytes reach no decoder but the
 * isolated one, and the memory cache key is the message id. A message without one has no picture
 * row and the card is text only.
 *
 * One control for a screen reader: a button that says "Link preview: title, host", with the picture
 * silent. A tap opens the page, through the same path a link in the text takes.
 *
 * Drawn in [onBubble], the colour the bubble's own text is in, as the quote block is.
 *
 * @param onClick the card was tapped.
 */
@Composable
internal fun LinkPreviewCard(
    preview: LinkPreviewUi,
    messageId: String,
    onBubble: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    bubbleFill: Color = Color.Unspecified,
) {
    if (preview.domainOnly) {
        DomainCard(preview, onBubble, onClick, modifier)
        return
    }
    val shape = RoundedCornerShape(Dimensions.cornerRadiusMedium)
    val description = stringResource(R.string.chat_link_preview_a11y, preview.title, preview.host)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(onBubble.copy(alpha = QuoteBlockDefaults.FILL_ALPHA), shape)
            .clickable(role = Role.Button, onClick = onClick)
            .clearAndSetSemantics {
                contentDescription = description
                role = Role.Button
                onClick {
                    onClick()
                    true
                }
            },
    ) {
        if (preview.hasThumb) {
            AttachmentImage(
                model = LinkPreviewImageRef(messageId),
                // The card says what it is once, as a whole
                contentDescription = null,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(LinkPreviewDefaults.ThumbHeight),
                contentScale = ContentScale.Crop,
            )
        }
        Column(
            modifier = Modifier.padding(horizontal = Dimensions.spacingSmall, vertical = Dimensions.spacingSmall),
            verticalArrangement = Arrangement.spacedBy(Dimensions.messageRowSpacing / 2),
        ) {
            Text(
                text = preview.title,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = onBubble,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            preview.description?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MessageItemDefaults.dimmedText(onBubble, quoteFill(onBubble, bubbleFill)),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = preview.host,
                style = MaterialTheme.typography.labelSmall,
                color = onBubble.copy(alpha = MessageItemDefaults.META_ALPHA),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** The compact card of a whistle thread: a link icon and the host, nothing fetched. */
@Composable
private fun DomainCard(
    preview: LinkPreviewUi,
    onBubble: Color,
    onClick: () -> Unit,
    modifier: Modifier,
) {
    val shape = RoundedCornerShape(Dimensions.cornerRadiusMedium)
    val description = stringResource(R.string.chat_link_domain_a11y, preview.host)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(onBubble.copy(alpha = QuoteBlockDefaults.FILL_ALPHA), shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = Dimensions.spacingSmall, vertical = Dimensions.spacingSmall)
            .clearAndSetSemantics {
                contentDescription = description
                role = Role.Button
                onClick {
                    onClick()
                    true
                }
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
    ) {
        NyxIcon(
            glyph = NyxIcons.Link,
            contentDescription = null,
            tint = onBubble.copy(alpha = MessageItemDefaults.META_ALPHA),
            modifier = Modifier.size(DomainCardDefaults.IconSize),
        )
        Text(
            text = preview.host,
            style = MaterialTheme.typography.labelLarge,
            color = onBubble,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

internal object DomainCardDefaults {
    val IconSize = 16.dp
}

internal object LinkPreviewDefaults {
    /** The height of the picture on the card, cropped to the card's width. */
    val ThumbHeight = 120.dp
}

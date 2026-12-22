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
import androidx.compose.material3.CircularProgressIndicator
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
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.Dimensions

/**
 * The preview the next message will carry, above the composer's field, with an X to drop it.
 *
 * The caller puts it on the composer's glass and measures it into the list's bottom padding; this
 * draws only the content, as [ReplyBar] does. While the page loads there is no title yet: the host
 * shows with a progress mark. It draws no picture: the thumbnail is bytes from a page, and bytes
 * from a page decode only in the isolated process, which the bubble's card reaches by message id.
 *
 * @param host the site the link goes to.
 * @param title the page's title, or null while it loads.
 * @param description the page's description, if it has one.
 * @param onDismiss the X.
 */
@Composable
internal fun ComposerLinkPreview(
    host: String,
    title: String?,
    description: String?,
    onDismiss: () -> Unit,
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
        Box(
            modifier = Modifier
                .padding(vertical = Dimensions.spacingSmall)
                .fillMaxHeight()
                .width(QuoteBlockDefaults.BarWidth)
                .background(onSurface),
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = Dimensions.spacingSmall, vertical = Dimensions.spacingSmall),
            verticalArrangement = Arrangement.spacedBy(Dimensions.messageRowSpacing / 2),
        ) {
            if (title != null) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            description?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = onSurface.copy(alpha = MessageItemDefaults.BODY_ALPHA),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingXSmall),
            ) {
                if (title == null) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(Dimensions.iconSizeInline),
                        strokeWidth = Dimensions.borderWidthMedium,
                        color = onSurface.copy(alpha = MessageItemDefaults.META_ALPHA),
                    )
                }
                Text(
                    text = host,
                    style = MaterialTheme.typography.labelSmall,
                    color = onSurface.copy(alpha = MessageItemDefaults.META_ALPHA),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        IconButton(onClick = onDismiss, modifier = Modifier.size(Dimensions.minTouchTarget)) {
            NyxIcon(
                glyph = NyxIcons.X,
                contentDescription = stringResource(R.string.chat_link_preview_dismiss),
                tint = onSurface,
                modifier = Modifier.size(Dimensions.iconSizeMedium),
            )
        }
    }
}

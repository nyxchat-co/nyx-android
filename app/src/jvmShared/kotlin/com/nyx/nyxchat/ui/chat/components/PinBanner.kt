package com.nyx.nyxchat.ui.chat.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.PinnedMessage
import com.nyx.nyxchat.ui.chat.ComposerGlassShape
import com.nyx.nyxchat.ui.chats.attachmentPreviewRes
import com.nyx.nyxchat.ui.components.glassFill
import com.nyx.nyxchat.ui.icons.NyxGlyph
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.NyxTheme

/**
 * The newest pin of the chat under its header: who sent it, a line of what it is (an icon and a
 * label for media), on the composer's glass, and "2/3" when the chat has more than one. A tap goes to the message and a long
 * press, or a tap on the pin at the end, offers to unpin it.
 *
 * @param senderName who sent the pinned message, as the chat names them
 */
@Composable
internal fun PinBanner(
    pin: PinnedMessage,
    senderName: String,
    position: Int,
    total: Int,
    onClick: () -> Unit,
    onUnpinClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val goLabel = stringResource(R.string.pin_banner_go)
    val unpinLabel = stringResource(R.string.pin_action_unpin)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = Dimensions.spacingSmall, vertical = Dimensions.spacingXSmall)
            .glassFill(ComposerGlassShape)
            .combinedClickable(onClickLabel = goLabel, role = Role.Button, onLongClickLabel = unpinLabel.takeIf { onUnpinClick != null }, onLongClick = onUnpinClick, onClick = onClick)
            .padding(start = Dimensions.contentPaddingHorizontal)
            .sizeIn(minHeight = Dimensions.minTouchTarget),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Dimensions.textGapTight)) {
            Text(
                text = senderName,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
                color = NyxTheme.colors.content,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            PinPreview(pin)
        }
        if (total > 1) {
            val positionLabel = stringResource(R.string.pin_banner_position, position, total)
            Text(
                text = "$position/$total",
                style = MaterialTheme.typography.bodySmall,
                color = NyxTheme.colors.contentSecondary,
                modifier = Modifier.clearAndSetSemantics { contentDescription = positionLabel },
            )
        }
        NyxIcon(
            glyph = NyxIcons.Pin,
            contentDescription = if (onUnpinClick != null) unpinLabel else stringResource(R.string.pin_banner_description),
            tint = NyxTheme.colors.content,
            modifier = Modifier
                .size(Dimensions.minTouchTarget)
                .then(if (onUnpinClick != null) Modifier.clickable(role = Role.Button, onClick = onUnpinClick) else Modifier)
                .padding((Dimensions.minTouchTarget - Dimensions.iconSizeMedium) / 2),
        )
    }
}

@Composable
private fun PinPreview(pin: PinnedMessage) {
    val icon = pin.type.mediaIcon()
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingXSmall)) {
        if (icon != null) {
            NyxIcon(glyph = icon, contentDescription = null, tint = NyxTheme.colors.contentSecondary, modifier = Modifier.size(Dimensions.iconSizeSmall))
        }
        Text(
            text = attachmentPreviewRes(pin.type, pin.text)?.let { stringResource(it) } ?: pin.text,
            style = MaterialTheme.typography.bodySmall,
            color = NyxTheme.colors.contentSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** The icon a banner draws before a media message; null for a message that is text. */
private fun MessageType.mediaIcon(): NyxGlyph? = when (this) {
    MessageType.IMAGE -> NyxIcons.Photo
    MessageType.VIDEO -> NyxIcons.Video
    MessageType.AUDIO -> NyxIcons.Microphone
    MessageType.FILE -> NyxIcons.FileDescription
    MessageType.TEXT, MessageType.LOCATION, MessageType.SYSTEM -> null
}

package com.nyx.nyxchat.ui.chat.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import com.nyx.nyxchat.domain.model.ReplyToCodec
import com.nyx.nyxchat.ui.chat.LocalChatLook
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.Dimensions

/**
 * The message being edited, above the composer's field, with an X that leaves edit mode and
 * brings back the draft the composer held. It takes the reply bar's place and look, so the caller
 * puts it on the composer's glass and measures it into the list's bottom padding.
 *
 * @param original the text of the message as it stands, cut to a line.
 * @param onCancel the X.
 */
@Composable
internal fun EditBar(
    original: String,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val onSurface = MaterialTheme.colorScheme.onSurface
    val marked = LocalChatLook.current.checkedEdit
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .padding(start = Dimensions.spacingMedium),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (marked) QuoteMark()
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = Dimensions.spacingSmall, vertical = Dimensions.spacingSmall),
            verticalArrangement = Arrangement.spacedBy(Dimensions.messageRowSpacing / 2),
        ) {
            Text(
                text = stringResource(R.string.chat_edit_title),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = ReplyToCodec.snippetOf(original),
                style = MaterialTheme.typography.bodySmall,
                color = onSurface.copy(alpha = MessageItemDefaults.BODY_ALPHA),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!marked) {
                NyxIcon(
                    glyph = NyxIcons.Pencil,
                    // The title beside it says it
                    contentDescription = null,
                    tint = onSurface,
                    modifier = Modifier.size(Dimensions.iconSizeSmall),
                )
            }
            IconButton(onClick = onCancel, modifier = Modifier.size(Dimensions.minTouchTarget)) {
                NyxIcon(
                    glyph = NyxIcons.X,
                    contentDescription = stringResource(R.string.chat_edit_cancel),
                    tint = onSurface,
                    modifier = Modifier.size(Dimensions.iconSizeMedium),
                )
            }
        }
    }
}

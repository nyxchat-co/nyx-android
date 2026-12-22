package com.nyx.nyxchat.ui.chat.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.Dimensions

/**
 * The composer's "+" attach control (`docs/protocols/attachments.md`, "On the device"): a 24dp glyph inside a 48dp
 * touch target.
 *
 * While [enabled] it opens the attach sheet; otherwise it is dimmed and takes no tap.
 *
 * While [busy], picks are being read for their kind: the glyph gives way to a spinner and
 * the control takes no tap until the sheet's decision is in.
 */
@Composable
fun AttachButton(
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    busy: Boolean = false,
) {
    val label = stringResource(R.string.content_desc_attach)
    Box(
        modifier = modifier
            .size(Dimensions.minTouchTarget)
            .clip(CircleShape)
            .clickable(enabled = enabled && !busy, onClickLabel = label, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (busy) {
            CircularProgressIndicator(
                modifier = Modifier.size(Dimensions.iconSizeMedium),
                color = MaterialTheme.colorScheme.onBackground,
                strokeWidth = Dimensions.borderWidthMedium,
            )
        } else {
            NyxIcon(
                glyph = NyxIcons.Plus,
                contentDescription = label,
                tint = MaterialTheme.colorScheme.onBackground.copy(alpha = if (enabled) 1f else AttachmentDefaults.DISABLED_ALPHA),
                modifier = Modifier.size(Dimensions.iconSizeMedium),
            )
        }
    }
}

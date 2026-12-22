package com.nyx.nyxchat.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.settings.components.SettingsCard
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.NyxTheme

/**
 * Error box for QR errors, a failed delete and other temporary messages. It is a settings card
 * with the warning triangle, the message and an optional underlined action (a retry) that reads
 * as a button to assistive tech. The card sits 20.dp from the sides and 8.dp from what is above
 * and below, like the iOS banner slot.
 */
@Composable
fun ErrorBanner(
    message: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    SettingsCard(modifier = modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Dimensions.settingsRowHorizontalPadding, vertical = Dimensions.settingsRowVerticalPadding)
                // A banner appears without the user touching anything, so nothing would otherwise
                // announce it. Polite waits for the current utterance to finish; mergeDescendants
                // makes the icon label and the message land as one announcement instead of two.
                .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingMedium),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NyxIcon(
                glyph = NyxIcons.AlertTriangle,
                contentDescription = stringResource(R.string.content_desc_error),
                modifier = Modifier.size(Dimensions.iconSizeMedium),
                tint = NyxTheme.colors.content,
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            if (actionLabel != null && onAction != null) {
                Text(
                    text = actionLabel,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    textDecoration = TextDecoration.Underline,
                    modifier = Modifier
                        .clickable(role = Role.Button, onClick = onAction)
                        .padding(vertical = 8.dp),
                )
            }
        }
    }
}

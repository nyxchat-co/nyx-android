package com.nyx.nyxchat.ui.settings.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.Dimensions

/**
 * One tappable line in a [SettingsSection]: a label, optional supporting copy, and either a
 * current value or a caller-supplied trailing slot.
 *
 * Accessibility notes:
 * - [onClickLabel] is what a screen reader announces for the action ("Change PIN"), so it is
 *   required rather than optional — a row with no spoken action is a row a screen reader user
 *   cannot understand.
 * - The row is at least `Dimensions.settingsRowMinHeight` (56.dp) tall, clearing the 48.dp
 *   minimum target without a `minimumInteractiveComponentSize()` wrapper.
 * - The chevron is decorative: the row's own click semantics already say it is actionable.
 *   Pass `showChevron = false` for an informational row that goes nowhere.
 */
@Composable
fun SettingsRow(
    label: String,
    onClick: () -> Unit,
    onClickLabel: String,
    modifier: Modifier = Modifier,
    supportingText: String? = null,
    value: String? = null,
    enabled: Boolean = true,
    showChevron: Boolean = true,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(
                enabled = enabled,
                onClickLabel = onClickLabel,
                role = Role.Button,
                onClick = onClick,
            )
            .defaultMinSize(minHeight = Dimensions.settingsRowMinHeight)
            .padding(
                horizontal = Dimensions.settingsRowHorizontalPadding,
                vertical = Dimensions.settingsRowVerticalPadding,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingMedium),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            // Air between the label and the paragraph under it, the same in every section
            verticalArrangement = Arrangement.spacedBy(Dimensions.textGapTight),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.titleMedium,
                // Not dimmed when disabled: the only disabled row is informational, not unavailable.
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = SettingsDefaults.LABEL_ALPHA),
            )
            supportingText?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = SettingsDefaults.SUPPORTING_ALPHA),
                )
            }
        }

        // Rendered independently of the trailing slot. Nesting it inside the `else` branch
        // meant any row supplying a trailing composable silently dropped its value.
        value?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = SettingsDefaults.SUPPORTING_ALPHA),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        // The trailing slot substitutes for the chevron, not for the value.
        if (trailing != null) {
            trailing()
        } else if (showChevron) {
            NyxIcon(
                // AutoMirrored so the chevron points the other way under an RTL locale.
                glyph = NyxIcons.ChevronRight,
                // Decorative: the row already carries the click semantics and its label.
                contentDescription = null,
                modifier = Modifier.size(Dimensions.settingsRowTrailingIconSize),
                tint = MaterialTheme.colorScheme.onSurface.copy(alpha = SettingsDefaults.CHEVRON_ALPHA),
            )
        }
    }
}

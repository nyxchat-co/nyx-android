package com.nyx.nyxchat.ui.settings.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import com.nyx.nyxchat.ui.theme.Dimensions

/**
 * A settings line whose whole row toggles a `Switch`.
 *
 * The row owns the interaction, not the switch: `Switch(onCheckedChange = null)` makes the
 * control non-focusable so a screen reader announces one target instead of two, and a
 * thumb-sized tap area becomes a full-width one.
 *
 * `Modifier.toggleable` has no `onValueChangeLabel` (unlike `clickable`'s `onClickLabel`), so
 * the spoken action label is installed by a `.semantics {}` placed **after** `.toggleable()` —
 * later entries win for the same key, and a `null` action swaps the label while keeping
 * toggleable's own action wired up. Placed before, it is silently overwritten.
 */
@Composable
fun SettingsToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    onToggleLabel: String,
    toggleStateDescription: String,
    modifier: Modifier = Modifier,
    supportingText: String? = null,
    enabled: Boolean = true,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .semantics {
                stateDescription = toggleStateDescription
                onClick(label = onToggleLabel, action = null)
            }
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
                color = MaterialTheme.colorScheme.onSurface.copy(
                    alpha = if (enabled) SettingsDefaults.LABEL_ALPHA else SettingsDefaults.DISABLED_ALPHA,
                ),
            )
            supportingText?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = SettingsDefaults.SUPPORTING_ALPHA),
                )
            }
        }

        Switch(
            checked = checked,
            // null: the enclosing row is the single accessibility target and click handler.
            onCheckedChange = null,
            enabled = enabled,
            colors = SwitchDefaults.colors(
                // On is white with a dark thumb, not the brand colour: it reads as a plain on/off
                // and keeps the accent for actions
                checkedThumbColor = MaterialTheme.colorScheme.background,
                checkedTrackColor = MaterialTheme.colorScheme.onBackground,
                checkedBorderColor = MaterialTheme.colorScheme.onBackground,
                uncheckedThumbColor = MaterialTheme.colorScheme.onSurface.copy(
                    alpha = SettingsDefaults.SECONDARY_ALPHA,
                ),
                uncheckedTrackColor = MaterialTheme.colorScheme.onSurface.copy(
                    alpha = SettingsDefaults.SURFACE_ALPHA,
                ),
                uncheckedBorderColor = MaterialTheme.colorScheme.onSurface.copy(
                    alpha = SettingsDefaults.BORDER_ALPHA,
                ),
            ),
        )
    }
}

package com.nyx.nyxchat.ui.settings.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.components.SelectionMark
import com.nyx.nyxchat.ui.theme.Dimensions

/** One choice of a group, announced as a radio button with its state spoken. */
@Composable
fun ChoiceRow(
    label: String,
    description: String?,
    selected: Boolean,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val selectedLabel = stringResource(R.string.settings_lock_timeout_selected)
    val notSelectedLabel = stringResource(R.string.settings_lock_timeout_not_selected)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect)
            .semantics { stateDescription = if (selected) selectedLabel else notSelectedLabel }
            .defaultMinSize(minHeight = Dimensions.settingsRowMinHeight)
            .padding(horizontal = Dimensions.settingsRowHorizontalPadding, vertical = Dimensions.settingsRowVerticalPadding),
        horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingMedium),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(Dimensions.spacingXSmall),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface.copy(
                    alpha = if (selected) SettingsDefaults.LABEL_ALPHA else SettingsDefaults.SECONDARY_ALPHA,
                ),
            )
            description?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = SettingsDefaults.SUPPORTING_ALPHA),
                )
            }
        }
        SelectionMark(selected = selected)
    }
}

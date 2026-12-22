package com.nyx.nyxchat.ui.settings.components

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.security.AppLockTimeout
import com.nyx.nyxchat.ui.components.BottomSheetModal
import com.nyx.nyxchat.ui.components.SelectionMark
import com.nyx.nyxchat.ui.theme.Dimensions
import dev.chrisbanes.haze.HazeState

/**
 * Bottom sheet for picking how long Nyx may stay backgrounded before it re-locks.
 *
 * Deliberately shaped like `LanguageSelectionModal` — same `BottomSheetModal` chrome, same
 * `SelectionMark` on every row — because both are "pick exactly one" sheets and the
 * user should not have to learn a second pattern. The search field is dropped: four fixed rows
 * do not need filtering.
 */
@Composable
fun LockTimeoutModal(
    selected: AppLockTimeout,
    onSelect: (AppLockTimeout) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
) {
    BottomSheetModal(
        title = stringResource(R.string.settings_lock_timeout_title),
        onDismiss = onDismiss,
        modifier = modifier,
        hazeState = hazeState,
    ) {
        val selectedLabel = stringResource(R.string.settings_lock_timeout_selected)
        val notSelectedLabel = stringResource(R.string.settings_lock_timeout_not_selected)

        Column(
            modifier = Modifier
                .fillMaxWidth()
                // Announces the four rows as one radio group, so a screen reader reads
                // "2 of 4" rather than four unrelated buttons.
                .selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(Dimensions.spacingXSmall),
        ) {
            AppLockTimeout.entries.forEach { timeout ->
                val isSelected = timeout == selected
                LockTimeoutItem(
                    label = stringResource(timeout.labelRes()),
                    isSelected = isSelected,
                    stateLabel = if (isSelected) selectedLabel else notSelectedLabel,
                    onClick = { onSelect(timeout) },
                )
            }
        }
    }
}

@Composable
private fun LockTimeoutItem(
    label: String,
    isSelected: Boolean,
    stateLabel: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .selectable(
                selected = isSelected,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .semantics { stateDescription = stateLabel }
            .background(
                color = if (isSelected) {
                    MaterialTheme.colorScheme.onSurface.copy(alpha = SettingsDefaults.SURFACE_ALPHA)
                } else {
                    Color.Transparent
                },
                shape = RoundedCornerShape(Dimensions.cornerRadiusLarge),
            )
            // 48.dp minimum touch target, taller than the 40.dp language rows because this
            // sheet has only four of them and there is room to spare.
            .defaultMinSize(minHeight = Dimensions.minTouchTarget)
            .padding(horizontal = Dimensions.settingsRowHorizontalPadding),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface.copy(
                alpha = if (isSelected) SettingsDefaults.LABEL_ALPHA else SettingsDefaults.SECONDARY_ALPHA,
            ),
        )

        SelectionMark(selected = isSelected)
    }
}

/**
 * The localized label for a timeout rung.
 *
 * Kept next to the modal rather than on the enum: `AppLockTimeout` lives in `domain/` and must
 * stay free of Android resource ids.
 */
@StringRes
internal fun AppLockTimeout.labelRes(): Int = when (this) {
    AppLockTimeout.THIRTY_SECONDS -> R.string.settings_lock_timeout_30_seconds
    AppLockTimeout.ONE_MINUTE -> R.string.settings_lock_timeout_1_minute
    AppLockTimeout.FIVE_MINUTES -> R.string.settings_lock_timeout_5_minutes
    AppLockTimeout.FIFTEEN_MINUTES -> R.string.settings_lock_timeout_15_minutes
}

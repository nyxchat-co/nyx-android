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
import com.nyx.nyxchat.domain.attachment.model.MediaQuality
import com.nyx.nyxchat.ui.components.BottomSheetModal
import com.nyx.nyxchat.ui.components.SelectionMark
import com.nyx.nyxchat.ui.theme.Dimensions
import dev.chrisbanes.haze.HazeState

/**
 * Bottom sheet for picking the quality of the photos and videos Nyx sends (`docs/protocols/attachments.md`, "On the device"):
 * Standard or HD. Shaped like [LockTimeoutModal], the other "pick exactly one of a few" sheet of
 * Settings, with its two rows under the same radio group and the same check on the current choice.
 */
@Composable
fun MediaQualityModal(
    selected: MediaQuality,
    onSelect: (MediaQuality) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
) {
    BottomSheetModal(
        title = stringResource(R.string.settings_media_quality),
        onDismiss = onDismiss,
        modifier = modifier,
        hazeState = hazeState,
    ) {
        MediaQualityOptions(selected = selected, onSelect = onSelect)
    }
}

/** The two rows, without the sheet chrome, which a dialog window keeps out of reach of a test. */
@Composable
internal fun MediaQualityOptions(
    selected: MediaQuality,
    onSelect: (MediaQuality) -> Unit,
    modifier: Modifier = Modifier,
) {
    val selectedLabel = stringResource(R.string.settings_lock_timeout_selected)
    val notSelectedLabel = stringResource(R.string.settings_lock_timeout_not_selected)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .selectableGroup(),
        verticalArrangement = Arrangement.spacedBy(Dimensions.spacingXSmall),
    ) {
        MediaQuality.entries.forEach { quality ->
            val isSelected = quality == selected
            MediaQualityItem(
                label = stringResource(quality.labelRes()),
                isSelected = isSelected,
                stateLabel = if (isSelected) selectedLabel else notSelectedLabel,
                onClick = { onSelect(quality) },
            )
        }
    }
}

@Composable
internal fun MediaQualityItem(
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
 * The localized label of a level.
 *
 * Kept next to the modal rather than on the enum: `MediaQuality` lives in `domain/` and must stay
 * free of Android resource ids.
 */
@StringRes
internal fun MediaQuality.labelRes(): Int = when (this) {
    MediaQuality.STANDARD -> R.string.settings_media_quality_standard
    MediaQuality.HD -> R.string.settings_media_quality_hd
}

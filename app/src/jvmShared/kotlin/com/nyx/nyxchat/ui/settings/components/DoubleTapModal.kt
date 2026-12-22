package com.nyx.nyxchat.ui.settings.components

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.chat.ReactionRules
import com.nyx.nyxchat.domain.model.DoubleTapChoice
import com.nyx.nyxchat.domain.model.DoubleTapKind
import com.nyx.nyxchat.ui.components.BottomSheetModal
import com.nyx.nyxchat.ui.theme.Dimensions
import dev.chrisbanes.haze.HazeState

/**
 * Bottom sheet for what a double tap on a message does: React, Reply, Edit or Off. Choosing React
 * shows the emoji of the quick reactions under it. Rows are those of [MediaQualityModal].
 *
 * [onSelect] gets the choice and whether the sheet closes with it: it stays open on React, whose
 * emoji is still to pick.
 */
@Composable
fun DoubleTapModal(
    selected: DoubleTapChoice,
    onSelect: (DoubleTapChoice, closeModal: Boolean) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
) {
    val selectedLabel = stringResource(R.string.settings_lock_timeout_selected)
    val notSelectedLabel = stringResource(R.string.settings_lock_timeout_not_selected)

    BottomSheetModal(
        title = stringResource(R.string.settings_double_tap),
        onDismiss = onDismiss,
        modifier = modifier,
        hazeState = hazeState,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(Dimensions.spacingXSmall),
        ) {
            DoubleTapKind.entries.forEach { kind ->
                val isSelected = kind == selected.kind
                MediaQualityItem(
                    label = stringResource(kind.labelRes()),
                    isSelected = isSelected,
                    stateLabel = if (isSelected) selectedLabel else notSelectedLabel,
                    onClick = { onSelect(selected.copy(kind = kind), kind != DoubleTapKind.REACT) },
                )
            }
            if (selected.kind == DoubleTapKind.REACT) {
                Text(
                    text = stringResource(R.string.settings_double_tap_emoji),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = SettingsDefaults.SUPPORTING_ALPHA),
                    modifier = Modifier.padding(horizontal = Dimensions.settingsRowHorizontalPadding),
                )
                ReactionRules.QUICK_EMOJI.forEach { emoji ->
                    val isSelected = emoji == selected.emoji
                    MediaQualityItem(
                        label = emoji,
                        isSelected = isSelected,
                        stateLabel = if (isSelected) selectedLabel else notSelectedLabel,
                        onClick = { onSelect(selected.copy(emoji = emoji), true) },
                    )
                }
            }
        }
    }
}

/** The current choice for the Settings row: "React ❤️" for a reaction, the action's name otherwise. */
@Composable
internal fun DoubleTapChoice.valueText(): String = when (kind) {
    DoubleTapKind.REACT -> stringResource(R.string.settings_double_tap_react_value, emoji)
    else -> stringResource(kind.labelRes())
}

/** Kept next to the modal, like [labelRes] of the media quality: the domain enum has no resource ids. */
@StringRes
internal fun DoubleTapKind.labelRes(): Int = when (this) {
    DoubleTapKind.REACT -> R.string.settings_double_tap_react
    DoubleTapKind.REPLY -> R.string.settings_double_tap_reply
    DoubleTapKind.EDIT -> R.string.settings_double_tap_edit
    DoubleTapKind.OFF -> R.string.settings_double_tap_off
}

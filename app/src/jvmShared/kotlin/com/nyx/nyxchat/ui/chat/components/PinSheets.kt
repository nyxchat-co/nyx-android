package com.nyx.nyxchat.ui.chat.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.chat.PinDuration
import com.nyx.nyxchat.domain.chat.PinRules
import com.nyx.nyxchat.ui.components.BottomSheetModal
import com.nyx.nyxchat.ui.components.ChatMenuItem
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.FloatingSheetActions
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import dev.chrisbanes.haze.HazeState

/**
 * How long a pin lasts: each [PinDuration] with [PinRules.DEFAULT_DURATION] marked first, and Pin
 * to confirm the one marked.
 */
@Composable
internal fun PinDurationSheet(
    onPin: (PinDuration) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
) {
    var chosen by remember { mutableStateOf(PinRules.DEFAULT_DURATION) }
    BottomSheetModal(
        title = stringResource(R.string.pin_sheet_title),
        onDismiss = onDismiss,
        modifier = modifier,
        hazeState = hazeState,
        scrollable = false,
    ) {
        FloatingSheetActions(
            modifier = Modifier.weight(1f, fill = false),
            buttons = {
                GlassButton(
                    text = stringResource(R.string.pin_action_pin),
                    onClick = { onPin(chosen) },
                    fillMaxWidth = true,
                    icon = null,
                    size = ButtonSize.Medium,
                    fitOneLine = true,
                )
                FlatButton(
                    text = stringResource(R.string.button_cancel),
                    onClick = onDismiss,
                    fillMaxWidth = true,
                    size = ButtonSize.Medium,
                    fitOneLine = true,
                )
            },
        ) {
            Column(modifier = Modifier.selectableGroup()) {
                PinDuration.entries.forEach { duration ->
                    RadioChoiceRow(label = stringResource(duration.labelRes()), selected = duration == chosen, onClick = { chosen = duration })
                }
            }
        }
    }
}

private fun PinDuration.labelRes(): Int = when (this) {
    PinDuration.DAY -> R.string.pin_duration_day
    PinDuration.WEEK -> R.string.pin_duration_week
    PinDuration.MONTH -> R.string.pin_duration_month
    PinDuration.FOREVER -> R.string.pin_duration_forever
}

/** What the banner offers on the pin it shows: take it off. */
@Composable
internal fun UnpinSheet(
    onUnpin: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
) {
    BottomSheetModal(
        title = stringResource(R.string.pin_banner_description),
        onDismiss = onDismiss,
        modifier = modifier,
        hazeState = hazeState,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = Dimensions.paddingSmall)) {
            ChatMenuItem(label = stringResource(R.string.pin_action_unpin), icon = NyxIcons.PinnedOff, onClick = onUnpin)
            ChatMenuItem(label = stringResource(R.string.button_cancel), icon = NyxIcons.X, onClick = onDismiss)
        }
    }
}

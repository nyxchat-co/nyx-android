package com.nyx.nyxchat.ui.settings.components

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageTextSize
import com.nyx.nyxchat.ui.chat.components.OwnMessageRow
import com.nyx.nyxchat.ui.components.BottomSheetModal
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.bottomAction
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.LocalMessageTextSize
import dev.chrisbanes.haze.HazeState

/**
 * Bottom sheet for picking how large message text is drawn: Small, Normal, Large or Extra large.
 * A sample bubble at the chosen size stands above the rows, which are those of [MediaQualityModal].
 * A tap stores the size and leaves the sheet open; Done, a swipe down and Back close it.
 */
@Composable
fun MessageTextSizeModal(
    selected: MessageTextSize,
    onSelect: (MessageTextSize) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
) {
    val selectedLabel = stringResource(R.string.settings_lock_timeout_selected)
    val notSelectedLabel = stringResource(R.string.settings_lock_timeout_not_selected)

    BottomSheetModal(
        title = stringResource(R.string.settings_message_text_size),
        onDismiss = onDismiss,
        modifier = modifier,
        hazeState = hazeState,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(Dimensions.spacingXSmall),
        ) {
            CompositionLocalProvider(LocalMessageTextSize provides selected) {
                OwnMessageRow(
                    content = stringResource(R.string.settings_message_text_size_sample),
                    time = "09:16",
                    status = MessageStatus.SENT,
                    startsRun = true,
                    modifier = Modifier.padding(bottom = Dimensions.spacingSmall),
                )
            }
            MessageTextSize.entries.forEach { size ->
                val isSelected = size == selected
                MediaQualityItem(
                    label = stringResource(size.labelRes()),
                    isSelected = isSelected,
                    stateLabel = if (isSelected) selectedLabel else notSelectedLabel,
                    onClick = { onSelect(size) },
                )
            }
        }
        GlassButton(
            text = stringResource(R.string.backup_action_done),
            modifier = Modifier.bottomAction(),
            onClick = onDismiss,
            fillMaxWidth = true,
            size = ButtonSize.Large,
        )
    }
}

@StringRes
internal fun MessageTextSize.labelRes(): Int = when (this) {
    MessageTextSize.SMALL -> R.string.settings_message_text_size_small
    MessageTextSize.NORMAL -> R.string.settings_message_text_size_normal
    MessageTextSize.LARGE -> R.string.settings_message_text_size_large
    MessageTextSize.EXTRA_LARGE -> R.string.settings_message_text_size_extra_large
}

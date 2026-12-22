package com.nyx.nyxchat.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.model.MuteDuration
import com.nyx.nyxchat.ui.chat.components.RadioChoiceRow
import dev.chrisbanes.haze.HazeState

/** How long to mute: a tap on a choice sends it to [onChoose], which closes the sheet. */
@Composable
fun MuteSheet(
    onChoose: (MuteDuration) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
) {
    BottomSheetModal(
        title = stringResource(R.string.mute_sheet_title),
        onDismiss = onDismiss,
        modifier = modifier,
        hazeState = hazeState,
    ) {
        MuteDuration.entries.forEach { duration ->
            RadioChoiceRow(label = stringResource(duration.labelRes()), selected = false, onClick = { onChoose(duration) })
        }
    }
}

private fun MuteDuration.labelRes(): Int = when (this) {
    MuteDuration.HOUR -> R.string.mute_for_1_hour
    MuteDuration.EIGHT_HOURS -> R.string.mute_for_8_hours
    MuteDuration.DAY -> R.string.mute_for_1_day
    MuteDuration.WEEK -> R.string.mute_for_1_week
    MuteDuration.ALWAYS -> R.string.mute_always
}

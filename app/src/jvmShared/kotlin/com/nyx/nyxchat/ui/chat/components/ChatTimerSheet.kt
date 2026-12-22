package com.nyx.nyxchat.ui.chat.components

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.control.ChatTimerCodec
import com.nyx.nyxchat.ui.chat.SystemLineText
import com.nyx.nyxchat.ui.components.BottomSheetModal
import com.nyx.nyxchat.ui.components.SelectionMark
import com.nyx.nyxchat.ui.platform.currentLocale
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme
import dev.chrisbanes.haze.HazeState

/**
 * The disappearing-messages choice of a chat: Off and each of [ChatTimerCodec.CHOICES], the
 * current one marked. A tap on a choice sends it to [onChoose], which closes the sheet.
 *
 * @param currentSecs the chat's timer now, 0 for off; a value outside the choices, such as a
 *   peer's 30 seconds, marks none.
 * @param title the sheet's title; the chat's own when it is not the default for new chats
 * @param explainer the line under the title, worded for the chat or for the default
 */
@Composable
fun ChatTimerSheet(
    currentSecs: Int,
    onChoose: (Int) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
    @StringRes title: Int = R.string.chat_menu_action_disappearing,
    @StringRes explainer: Int = R.string.chat_timer_explainer,
) {
    val locale = currentLocale()
    BottomSheetModal(
        title = stringResource(title),
        onDismiss = onDismiss,
        modifier = modifier,
        hazeState = hazeState,
    ) {
        Text(
            text = stringResource(explainer),
            fontFamily = Inter,
            fontSize = 12.sp,
            color = NyxTheme.colors.contentSecondary,
            modifier = Modifier.padding(start = 8.dp, top = 4.dp, end = 8.dp, bottom = Dimensions.textGap),
        )
        ChatTimerCodec.CHOICES.forEach { secs ->
            val label = if (secs == 0) stringResource(R.string.chat_timer_option_off) else SystemLineText.duration(locale, secs)
            RadioChoiceRow(label = label, selected = secs == currentSecs, onClick = { onChoose(secs) })
        }
    }
}

/** One choice of a sheet that picks a single value: the mark and the label, a radio button to a screen reader. */
@Composable
internal fun RadioChoiceRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .sizeIn(minHeight = Dimensions.minTouchTarget)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SelectionMark(selected = selected)
        Text(text = label, fontFamily = Inter, fontSize = 16.sp, fontWeight = FontWeight.Normal, color = NyxTheme.colors.content)
    }
}

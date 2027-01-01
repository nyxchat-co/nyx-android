package com.nyx.nyxchat.ui.chat.components

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.control.ChatTimerCodec
import com.nyx.nyxchat.ui.chat.SystemLineText
import com.nyx.nyxchat.ui.components.BottomSheetModal
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.LocalModalLook
import com.nyx.nyxchat.ui.components.SelectionMark
import com.nyx.nyxchat.ui.components.WindowActions
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.platform.currentLocale
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme
import dev.chrisbanes.haze.HazeState

/**
 * The disappearing-messages choice of a chat: Off and each of [ChatTimerCodec.CHOICES], the
 * current one marked. On the phone a tap on a choice sends it to [onChoose], which closes the sheet;
 * in a window the tap only picks, and Set sends what was picked.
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
    @StringRes explainer: Int = if (LocalModalLook.current.isWindow) R.string.desktop_timer_explainer else R.string.chat_timer_explainer,
) {
    val locale = currentLocale()
    BottomSheetModal(
        title = stringResource(title),
        onDismiss = onDismiss,
        modifier = modifier,
        hazeState = hazeState,
    ) {
        val isWindow = LocalModalLook.current.isWindow
        Text(
            text = stringResource(explainer),
            fontFamily = Inter,
            fontSize = if (isWindow) 14.sp else 12.sp,
            color = NyxTheme.colors.contentSecondary,
            modifier = Modifier.padding(start = 8.dp, top = 4.dp, end = 8.dp, bottom = Dimensions.textGap),
        )
        val label = @Composable { secs: Int -> if (secs == 0) stringResource(R.string.chat_timer_option_off) else SystemLineText.duration(locale, secs) }
        if (isWindow) {
            var picked by rememberSaveable(currentSecs) { mutableIntStateOf(currentSecs) }
            ChatTimerCodec.CHOICES.forEach { secs ->
                CheckedChoiceRow(label = label(secs), selected = secs == picked, onClick = { picked = secs })
            }
            WindowActions(Modifier.padding(start = 8.dp, top = 20.dp, end = 8.dp)) {
                FlatButton(text = stringResource(R.string.button_cancel), onClick = onDismiss, size = ButtonSize.Window)
                GlassButton(
                    text = stringResource(R.string.desktop_timer_set),
                    onClick = { if (picked == currentSecs) onDismiss() else onChoose(picked) },
                    size = ButtonSize.Window,
                    icon = null,
                )
            }
        } else {
            ChatTimerCodec.CHOICES.forEach { secs ->
                RadioChoiceRow(label = label(secs), selected = secs == currentSecs, onClick = { onChoose(secs) })
            }
        }
    }
}

/** A choice of a window's panel, a radio button with the check before the picked one. */
@Composable
internal fun CheckedChoiceRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Dimensions.cornerRadiusLarge))
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.spacedBy(Dimensions.paragraphGap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(18.dp)) {
            if (selected) NyxIcon(glyph = NyxIcons.Check, contentDescription = null, modifier = Modifier.fillMaxSize(), tint = NyxTheme.colors.content)
        }
        Text(text = label, style = MaterialTheme.typography.bodyMedium, color = NyxTheme.colors.content)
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

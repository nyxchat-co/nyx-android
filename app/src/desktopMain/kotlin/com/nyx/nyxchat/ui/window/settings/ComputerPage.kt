package com.nyx.nyxchat.ui.window.settings

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.devices.HistoryState
import com.nyx.nyxchat.ui.chats.HistoryBannerViewModel
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.ModalFrame
import com.nyx.nyxchat.ui.components.WindowNotice
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.security.PinStepUpHost
import com.nyx.nyxchat.ui.settings.LeaveStep
import com.nyx.nyxchat.ui.settings.UnlinkDeviceViewModel
import com.nyx.nyxchat.ui.setup.desktopHistoryLines
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.NyxTheme

/** Settings, This computer: the messages that are still on the phone, or may be, and the way to unlink it. */
@Composable
internal fun ComputerPage(history: HistoryBannerViewModel, unlink: UnlinkDeviceViewModel, back: SettingsBack?) {
    val messages by history.state.collectAsStateWithLifecycle()
    val leaving by unlink.leaving.collectAsStateWithLifecycle()
    PinStepUpHost(unlink.stepUp)
    val colors = NyxTheme.colors

    SettingsPage(stringResource(SettingsTopic.COMPUTER.titleRes()), back) {
        Text(stringResource(R.string.desktop_computer_linked), style = RowDetail, color = colors.contentSecondary, modifier = Modifier.padding(horizontal = 4.dp))
        messages?.takeIf { it != HistoryState.SETTLED }?.let { state -> SettingsCard { History(state, history::onTryNowClicked) } }
        SettingsCard {
            SettingsRow(
                label = stringResource(R.string.desktop_unlink_computer),
                detail = stringResource(if (leaving == LeaveStep.LEAVING) R.string.delete_account_progress else R.string.desktop_unlink_description),
                labelColor = colors.errorTextSoft,
                onClick = if (leaving == LeaveStep.IDLE) unlink::onUnlinkClicked else null,
                trailing = { RowGlyph(NyxIcons.Logout, tint = colors.errorTextSoft) },
            )
        }
    }

    if (leaving == LeaveStep.CONFIRMING) {
        ModalFrame(onDismiss = unlink::onUnlinkDismissed) {
            WindowNotice(title = stringResource(R.string.desktop_unlink_title), message = stringResource(R.string.desktop_unlink_message)) {
                FlatButton(text = stringResource(R.string.backup_action_cancel), onClick = unlink::onUnlinkDismissed, size = ButtonSize.Window)
                GlassButton(
                    text = stringResource(R.string.main_replaced_unlink_action),
                    onClick = unlink::onUnlinkConfirmed,
                    size = ButtonSize.Window,
                    icon = null,
                    pillColor = colors.danger,
                    pillContentColor = colors.onSolid,
                )
            }
        }
    }
}

/** What the message history of this computer waits for, or what brings it, with the button that asks the phone for it. */
@Composable
private fun History(state: HistoryState, onTransfer: () -> Unit) {
    val lines = desktopHistoryLines(state)
    SettingsRow(
        label = stringResource(R.string.desktop_history_title),
        detail = stringResource(if (state.stalled) lines.hint else lines.stage),
        trailing = {
            if (state.stalled) GlassButton(text = stringResource(R.string.linked_devices_history_action), onClick = onTransfer, size = ButtonSize.Window, icon = null)
        },
    )
}

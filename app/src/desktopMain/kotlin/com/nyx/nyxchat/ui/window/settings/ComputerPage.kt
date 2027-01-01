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
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.ModalFrame
import com.nyx.nyxchat.ui.components.WindowNotice
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.security.PinStepUpHost
import com.nyx.nyxchat.ui.settings.LeaveStep
import com.nyx.nyxchat.ui.settings.UnlinkDeviceViewModel
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.NyxTheme

/** Settings, This computer: the way to unlink it. */
@Composable
internal fun ComputerPage(unlink: UnlinkDeviceViewModel, back: SettingsBack?) {
    val leaving by unlink.leaving.collectAsStateWithLifecycle()
    PinStepUpHost(unlink.stepUp)
    val colors = NyxTheme.colors

    SettingsPage(stringResource(SettingsTopic.COMPUTER.titleRes()), back) {
        Text(stringResource(R.string.desktop_computer_linked), style = RowDetail, color = colors.contentSecondary, modifier = Modifier.padding(horizontal = 4.dp))
        val linkedBelowMaximum by unlink.linkedBelowMaximum.collectAsStateWithLifecycle()
        if (linkedBelowMaximum) {
            Text(stringResource(R.string.max_anonymity_relink_this), style = RowDetail, color = colors.content, modifier = Modifier.padding(horizontal = 4.dp))
        }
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

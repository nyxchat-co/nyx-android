package com.nyx.nyxchat.ui.window.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.ModalFrame
import com.nyx.nyxchat.ui.components.WindowNotice
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.security.PinStepUpHost
import com.nyx.nyxchat.ui.settings.HistoryStep
import com.nyx.nyxchat.ui.settings.LeaveStep
import com.nyx.nyxchat.ui.settings.LinkedHistoryViewModel
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.NyxTheme

/** Settings, This computer: the history this computer asks the phone for, and the way to unlink it. */
@Composable
internal fun ComputerPage(history: LinkedHistoryViewModel, back: SettingsBack?) {
    val step by history.step.collectAsStateWithLifecycle()
    val leaving by history.leaving.collectAsStateWithLifecycle()
    PinStepUpHost(history.stepUp)
    val colors = NyxTheme.colors

    SettingsPage(stringResource(SettingsTopic.COMPUTER.titleRes()), back) {
        Text(stringResource(R.string.desktop_computer_linked), style = RowDetail, color = colors.contentSecondary, modifier = Modifier.padding(horizontal = 4.dp))
        SettingsCard { History(step, history::onHistoryClicked) }
        SettingsCard {
            SettingsRow(
                label = stringResource(R.string.desktop_unlink_computer),
                detail = stringResource(if (leaving == LeaveStep.LEAVING) R.string.delete_account_progress else R.string.desktop_unlink_description),
                labelColor = colors.errorTextSoft,
                onClick = if (leaving == LeaveStep.IDLE) history::onUnlinkClicked else null,
                trailing = { RowGlyph(NyxIcons.Logout, tint = colors.errorTextSoft) },
            )
        }
    }

    if (leaving == LeaveStep.CONFIRMING) {
        ModalFrame(onDismiss = history::onUnlinkDismissed) {
            WindowNotice(title = stringResource(R.string.desktop_unlink_title), message = stringResource(R.string.desktop_unlink_message)) {
                FlatButton(text = stringResource(R.string.backup_action_cancel), onClick = history::onUnlinkDismissed, size = ButtonSize.Window)
                GlassButton(
                    text = stringResource(R.string.main_replaced_unlink_action),
                    onClick = history::onUnlinkConfirmed,
                    size = ButtonSize.Window,
                    icon = null,
                    pillColor = colors.danger,
                    pillContentColor = colors.onSolid,
                )
            }
        }
    }
}

/** The history of this computer: what it holds, why the last try failed, and the button that asks the phone for it. */
@Composable
private fun History(step: HistoryStep, onTransfer: () -> Unit) {
    val colors = NyxTheme.colors
    Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
            Text(stringResource(R.string.desktop_history_title), style = RowLabel, color = colors.content)
            val note = when (step) {
                HistoryStep.DONE -> R.string.linked_devices_history_done
                HistoryStep.RUNNING -> R.string.linked_devices_history_running
                else -> R.string.desktop_history_note
            }
            Text(stringResource(note), style = RowDetail, color = colors.contentSecondary, modifier = Modifier.padding(top = 2.dp))
            val failure = when (step) {
                HistoryStep.NOT_ON_NETWORK -> R.string.linked_devices_history_not_on_network
                HistoryStep.MAIN_AWAY -> R.string.linked_devices_history_main_away
                HistoryStep.FAILED -> R.string.linked_devices_history_failed
                else -> null
            }
            failure?.let { Text(stringResource(it), style = RowDetail, color = colors.errorTextSoft, modifier = Modifier.padding(top = 8.dp)) }
        }
        if (step != HistoryStep.RUNNING && step != HistoryStep.DONE) {
            GlassButton(text = stringResource(R.string.linked_devices_history_action), onClick = onTransfer, size = ButtonSize.Window, icon = null)
        }
    }
}

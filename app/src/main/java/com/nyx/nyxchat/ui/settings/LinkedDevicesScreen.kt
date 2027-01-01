package com.nyx.nyxchat.ui.settings

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.devices.LinkRefusal
import com.nyx.nyxchat.ui.backup.BackupActionScaffold
import com.nyx.nyxchat.ui.backup.BackupBottomActions
import com.nyx.nyxchat.ui.backup.ErrorLine
import com.nyx.nyxchat.ui.backup.ProgressPanel
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.InfoModal
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.qrscan.QrCodeSquare
import com.nyx.nyxchat.ui.security.PinStepUpHost
import com.nyx.nyxchat.ui.settings.components.SettingsCard
import com.nyx.nyxchat.ui.settings.components.SettingsDefaults
import com.nyx.nyxchat.ui.settings.components.SettingsRow
import com.nyx.nyxchat.ui.settings.components.SettingsSectionDivider
import com.nyx.nyxchat.ui.theme.ButtonSize

/** Settings -> Linked devices. Only the main device links, lists and removes; a linked device is told so. */
@Composable
fun LinkedDevicesScreen(
    navigationHandler: NavigationHandler,
    modifier: Modifier = Modifier,
    viewModel: LinkedDevicesViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    PinStepUpHost(viewModel.stepUp)

    val inProgress = state.busy || state.linking

    BackupActionScaffold(
        modifier = modifier,
        title = stringResource(R.string.linked_devices_title),
        subtitle = stringResource(if (state.isMain) R.string.linked_devices_subtitle else R.string.linked_devices_is_linked),
        onBack = { navigationHandler.navigateUp() },
        showButton = state.isMain && !state.scanning,
        button = { buttonModifier ->
            BackupBottomActions(
                primaryText = stringResource(R.string.linked_devices_link),
                onPrimary = viewModel::onLinkClicked,
                modifier = buttonModifier,
                primaryEnabled = !inProgress,
                secondaryText = if (inProgress) stringResource(R.string.backup_action_cancel) else null,
                onSecondary = viewModel::onLinkCancelled,
            )
        },
    ) {
        if (!state.isMain) {
            UnlinkDeviceSection()
            return@BackupActionScaffold
        }

        if (state.scanning) {
            Text(
                text = stringResource(R.string.linked_devices_scan_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = SettingsDefaults.SECONDARY_ALPHA),
            )
            // Only a linking code is taken here; a contact's code or a link is not
            QrCodeSquare(onCode = viewModel::onCodeScanned, modifier = Modifier.align(Alignment.CenterHorizontally))
            FlatButton(
                text = stringResource(R.string.backup_action_cancel),
                onClick = viewModel::onScanCancelled,
                fillMaxWidth = true,
                size = ButtonSize.Medium,
            )
            return@BackupActionScaffold
        }

        state.refusal?.let { ErrorLine(stringResource(it.messageRes())) }
        state.notice?.takeIf { it != LinkedDevicesNotice.LINKED }?.let { ErrorLine(stringResource(it.messageRes())) }
        if (inProgress) ProgressPanel(stringResource(LinkedDevicesNotice.LINKED.messageRes()))

        if (state.devices.isNotEmpty()) {
            SettingsCard {
                state.devices.forEachIndexed { index, row ->
                    if (index > 0) SettingsSectionDivider()
                    SettingsRow(
                        label = row.name.ifBlank { stringResource(R.string.linked_devices_pending_name) },
                        supportingText = when {
                            row.pending -> stringResource(R.string.linked_devices_pending)
                            // Tapping the row removes it, the first half of linking it again
                            row.linkedBelowMaximum -> stringResource(R.string.max_anonymity_relink_row)
                            row.cannotBeCut -> stringResource(R.string.linked_devices_cannot_cut)
                            else -> platformName(row.platform, stringResource(R.string.linked_devices_platform_computer))
                        },
                        onClick = { viewModel.onRemoveClicked(row) },
                        onClickLabel = stringResource(R.string.linked_devices_remove),
                    )
                }
            }
        } else {
            Text(
                text = stringResource(R.string.linked_devices_none),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = SettingsDefaults.SECONDARY_ALPHA),
            )
        }

        if (state.untold > 0 || state.held) RemovedDeviceLine(state.untold, state.mayDeclare, viewModel::onRemovedClicked)
    }

    state.removing?.let { row ->
        RemoveDeviceModal(row, state.maximum, onRemove = viewModel::onRemoveConfirmed, onLost = viewModel::onLostOrStolen, onCancel = viewModel::onRemoveDismissed)
    }
    if (state.declaring) RemovedDeviceModal(state.maximum, onLost = viewModel::onRemovedLost, onCancel = viewModel::onRemovedDismissed)
}

/** What is left of a removal: a button to say the device was lost or stolen, while that would still send something. */
@Composable
internal fun RemovedDeviceLine(untold: Int, mayDeclare: Boolean, onClick: () -> Unit) {
    val line = if (untold > 0) pluralStringResource(R.plurals.linked_devices_untold, untold, untold) else stringResource(R.string.linked_devices_not_cut)
    if (mayDeclare) {
        val lost = stringResource(R.string.linked_devices_lost)
        SettingsCard { SettingsRow(label = line, supportingText = lost, onClick = onClick, onClickLabel = lost) }
    } else {
        Text(
            text = line,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = SettingsDefaults.SECONDARY_ALPHA),
        )
    }
}

/** What saying so of a device already removed costs at this level. */
@Composable
internal fun RemovedDeviceModal(maximum: Boolean, onLost: () -> Unit, onCancel: () -> Unit) {
    InfoModal(
        isVisible = true,
        title = stringResource(R.string.linked_devices_removed_title),
        message = stringResource(if (maximum) R.string.linked_devices_lost_cost_maximum else R.string.linked_devices_lost_cost),
        primaryButtonText = stringResource(R.string.linked_devices_lost),
        secondaryButtonText = stringResource(R.string.backup_action_cancel),
        onPrimaryClick = onLost,
        onSecondaryClick = onCancel,
        onDismiss = onCancel,
    )
}

/** Removing a device, with the second choice for one that was lost or stolen and what that one costs at this level. */
@Composable
internal fun RemoveDeviceModal(row: LinkedDeviceRow, maximum: Boolean, onRemove: () -> Unit, onLost: () -> Unit, onCancel: () -> Unit) {
    val removal = stringResource(R.string.linked_devices_remove_message, row.name.ifBlank { stringResource(R.string.linked_devices_pending_name) })
    val cancel = stringResource(R.string.backup_action_cancel)
    // A device that never answered holds nothing, and no contact has heard of it
    val cost = if (row.pending) null else stringResource(if (maximum) R.string.linked_devices_lost_cost_maximum else R.string.linked_devices_lost_cost)
    // At Maximum, and for a device with no closing, the dialog says when to choose the other
    val choice = stringResource(R.string.linked_devices_lost_when).takeIf { cost != null && (maximum || row.cannotBeCut) }
    InfoModal(
        isVisible = true,
        title = stringResource(R.string.linked_devices_remove_title),
        message = listOfNotNull(removal, choice, cost).joinToString("\n\n"),
        primaryButtonText = stringResource(R.string.linked_devices_remove),
        secondaryButtonText = if (cost == null) cancel else stringResource(R.string.linked_devices_lost),
        onPrimaryClick = onRemove,
        onSecondaryClick = if (cost == null) onCancel else onLost,
        tertiaryButtonText = cancel.takeIf { cost != null },
        onTertiaryClick = onCancel,
        onDismiss = onCancel,
    )
}

/**
 * What the list says under a device for the platform code of its link: the product's name, the same in every
 * language, and [computer] for a desktop, whose code names no system. A code not known here is shown as it is.
 */
internal fun platformName(code: String, computer: String): String = when (code) {
    "android" -> "Android"
    "ios" -> "iOS"
    "macos" -> "macOS"
    "windows" -> "Windows"
    "linux" -> "Linux"
    "desktop" -> computer
    else -> code
}

internal fun LinkRefusal.messageRes(): Int = when (this) {
    LinkRefusal.NOT_MAIN -> R.string.linked_devices_refusal_not_main
    LinkRefusal.NO_SUBSCRIPTION -> R.string.linked_devices_refusal_no_subscription
    LinkRefusal.LEVEL_BELOW -> R.string.linked_devices_refusal_level
    LinkRefusal.LIMIT -> R.string.linked_devices_refusal_limit
    LinkRefusal.ALREADY_LINKED -> R.string.linked_devices_refusal_already
}

internal fun LinkedDevicesNotice.messageRes(): Int = when (this) {
    LinkedDevicesNotice.LINKED -> R.string.linked_devices_notice_linked
    LinkedDevicesNotice.FAILED -> R.string.linked_devices_notice_failed
    LinkedDevicesNotice.NOT_A_LINK_CODE -> R.string.linked_devices_notice_not_a_code
    LinkedDevicesNotice.UNREACHED_ON_REMOVE -> R.string.linked_devices_notice_unreached
}

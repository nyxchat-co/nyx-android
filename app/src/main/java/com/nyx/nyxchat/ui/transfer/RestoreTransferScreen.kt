package com.nyx.nyxchat.ui.transfer

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.backup.BackupScaffold
import com.nyx.nyxchat.ui.backup.ErrorLine
import com.nyx.nyxchat.ui.backup.KeepScreenOn
import com.nyx.nyxchat.ui.backup.ProgressPanel
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.NoScreenLockCard
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.qrscan.QrCodeSquare
import com.nyx.nyxchat.ui.settings.components.SettingsDefaults
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.welcome.messageRes

/** Onboarding, after the PIN: the new phone's side of a phone-to-phone transfer. */
@Composable
fun RestoreTransferScreen(
    navigationHandler: NavigationHandler,
    modifier: Modifier = Modifier,
    viewModel: RestoreTransferViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val phase = uiState.phase

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is RestoreTransferEvent.GoOn -> navigationHandler.navigateAndClearStack(event.route)
                RestoreTransferEvent.GoWelcome -> navigationHandler.navigateAndClearStack(Destinations.WELCOME)
            }
        }
    }
    KeepScreenOn(enabled = true)
    // Once the archive is arriving, Back does nothing: leaving would abandon a half-written restore.
    BackHandler(enabled = phase !is RestoreTransferPhase.Receiving && phase !is RestoreTransferPhase.OldPhoneNotTold, onBack = viewModel::onCancelClicked)
    BackHandler(enabled = phase is RestoreTransferPhase.Receiving || phase is RestoreTransferPhase.OldPhoneNotTold) { }

    BackupScaffold(
        modifier = modifier,
        title = stringResource(R.string.transfer_receive_title),
        subtitle = if (phase is RestoreTransferPhase.Scanning) stringResource(R.string.transfer_receive_scan_hint) else null,
        onBack = if (phase is RestoreTransferPhase.Receiving || phase is RestoreTransferPhase.OldPhoneNotTold) null else viewModel::onCancelClicked,
    ) {
        // A warning, not a gate: the transfer goes on
        if (uiState.showNoScreenLockWarning) {
            NoScreenLockCard()
        }
        when (phase) {
            is RestoreTransferPhase.Scanning -> {
                // The code goes to the transfer, never to the contact invites that share the scanner.
                QrCodeSquare(onCode = viewModel::onQrScanned, modifier = Modifier.align(Alignment.CenterHorizontally))
                uiState.error?.let { ErrorLine(stringResource(it.messageRes())) }
            }

            is RestoreTransferPhase.Connecting -> ProgressPanel(stringResource(R.string.transfer_receive_connecting))

            is RestoreTransferPhase.ShowingDigits -> {
                val spoken = phase.sas.toList().joinToString(" ")
                val description = stringResource(R.string.transfer_receive_digits_content_desc, spoken)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = Dimensions.spacingLarge)
                        .semantics {
                            liveRegion = LiveRegionMode.Polite
                            contentDescription = description
                        },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(Dimensions.spacingMedium),
                ) {
                    Text(
                        text = phase.sas,
                        style = MaterialTheme.typography.displayLarge,
                        color = MaterialTheme.colorScheme.onBackground,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        text = stringResource(R.string.transfer_receive_digits_instruction),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onBackground.copy(alpha = SettingsDefaults.SECONDARY_ALPHA),
                        textAlign = TextAlign.Center,
                    )
                }
            }

            is RestoreTransferPhase.Receiving -> ProgressPanel(message = stringResource(R.string.transfer_receive_receiving), bytes = phase.bytes)

            is RestoreTransferPhase.OldPhoneNotTold -> {
                Text(
                    text = stringResource(R.string.transfer_receive_old_phone_not_told),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                GlassButton(
                    text = stringResource(R.string.button_i_understand),
                    onClick = viewModel::onOldPhoneNoticeRead,
                    fillMaxWidth = true,
                    size = ButtonSize.Medium,
                )
            }
        }
        if (phase !is RestoreTransferPhase.Receiving && phase !is RestoreTransferPhase.OldPhoneNotTold) {
            FlatButton(
                text = stringResource(R.string.backup_action_cancel),
                onClick = viewModel::onCancelClicked,
                fillMaxWidth = true,
                size = ButtonSize.Medium,
            )
        }
    }
}

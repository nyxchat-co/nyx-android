package com.nyx.nyxchat.ui.transfer

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.backup.BackupActionScaffold
import com.nyx.nyxchat.ui.backup.BackupBottomActions
import com.nyx.nyxchat.ui.backup.ErrorLine
import com.nyx.nyxchat.ui.backup.KeepScreenOn
import com.nyx.nyxchat.ui.backup.ProgressPanel
import com.nyx.nyxchat.ui.backup.messageRes
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.GlassTextField
import com.nyx.nyxchat.ui.components.ShownWhenResumedEffect
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.security.MaxBrightness
import com.nyx.nyxchat.ui.security.PinStepUpHost
import com.nyx.nyxchat.ui.settings.components.SettingsDefaults
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.NyxTheme

/** Settings, Backup and transfer, Transfer to a new phone: the old phone's side. */
@Composable
fun SendTransferScreen(
    navigationHandler: NavigationHandler,
    modifier: Modifier = Modifier,
    viewModel: SendTransferViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val phase = uiState.phase

    ShownWhenResumedEffect(shown = phase is SendTransferPhase.Failed, onShown = viewModel::onOutcomeShown)
    KeepScreenOn(enabled = phase.isBusy)
    if (phase is SendTransferPhase.ShowingQr) MaxBrightness()
    // Back leaves a transfer that has not started sending; once data moves it waits for the end.
    BackHandler(enabled = phase.isBusy) {
        if (phase is SendTransferPhase.Starting || phase is SendTransferPhase.ShowingQr || phase is SendTransferPhase.EnterDigits) viewModel.onCancelClicked()
    }

    PinStepUpHost(viewModel.stepUp)

    var digits by remember(phase is SendTransferPhase.EnterDigits) { mutableStateOf("") }
    val retireFailed = (phase as? SendTransferPhase.Failed)?.failure == SendFailure.RetireFailed

    BackupActionScaffold(
        modifier = modifier,
        title = stringResource(R.string.transfer_send_title),
        onBack = if (phase.isBusy || phase is SendTransferPhase.Done) null else navigationHandler::navigateUp,
        showButton = phase is SendTransferPhase.Explainer || phase is SendTransferPhase.EnterDigits || phase is SendTransferPhase.Failed,
        button = { buttonModifier ->
            when (phase) {
                is SendTransferPhase.Explainer -> BackupBottomActions(
                    primaryText = stringResource(R.string.transfer_send_start),
                    onPrimary = viewModel::onStartClicked,
                    modifier = buttonModifier,
                )

                is SendTransferPhase.EnterDigits -> BackupBottomActions(
                    primaryText = stringResource(R.string.transfer_send_digits_confirm),
                    onPrimary = {
                        viewModel.onDigitsEntered(digits)
                        digits = ""
                    },
                    modifier = buttonModifier,
                    primaryEnabled = digits.length == SAS_LENGTH,
                    secondaryText = stringResource(R.string.transfer_send_digits_mismatch),
                    onSecondary = viewModel::onCancelClicked,
                )

                is SendTransferPhase.Failed -> BackupBottomActions(
                    primaryText = stringResource(R.string.backup_action_try_again),
                    onPrimary = if (retireFailed) viewModel::onRetryErase else viewModel::onTryAgain,
                    modifier = buttonModifier,
                    secondaryText = if (retireFailed) null else stringResource(R.string.backup_action_use_file),
                    onSecondary = {
                        navigationHandler.navigate(Destinations.BACKUP_CREATE) {
                            popUpTo(Destinations.TRANSFER_SEND) { inclusive = true }
                        }
                    },
                )

                else -> Unit
            }
        },
    ) { area ->
        when (phase) {
            is SendTransferPhase.Explainer -> {
                ExplainerLine(stringResource(R.string.transfer_send_explainer_wifi))
                ExplainerLine(stringResource(R.string.transfer_send_explainer_whistles))
                ExplainerLine(stringResource(R.string.transfer_send_explainer_erase))
            }

            is SendTransferPhase.Starting -> ProgressPanel(stringResource(R.string.transfer_send_starting))

            is SendTransferPhase.ShowingQr -> {
                Text(
                    text = stringResource(R.string.transfer_send_qr_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                phase.qr?.let { bitmap ->
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = stringResource(R.string.transfer_send_qr_content_desc),
                        modifier = Modifier
                            .align(Alignment.CenterHorizontally)
                            .widthIn(max = Dimensions.qrSquareMaxWidth)
                            .fillMaxWidth()
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(Dimensions.qrSquareCornerRadius))
                            .background(NyxTheme.colors.paper)
                            .padding(Dimensions.spacingSmall),
                        filterQuality = FilterQuality.None,
                    )
                }
                Text(
                    text = pluralStringResource(R.plurals.transfer_send_countdown, phase.secondsLeft, phase.secondsLeft),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = SettingsDefaults.SECONDARY_ALPHA),
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                )
                CancelButton(viewModel::onCancelClicked)
            }

            is SendTransferPhase.EnterDigits -> {
                Text(
                    text = stringResource(R.string.transfer_send_digits_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                GlassTextField(
                    value = digits,
                    onValueChange = { new -> digits = new.filter(Char::isDigit).take(SAS_LENGTH) },
                    label = stringResource(R.string.transfer_send_digits_label),
                    modifier = with(area) { Modifier.liftedOverButton() },
                    isError = phase.wrongEntries > 0,
                    supportingText = if (phase.wrongEntries > 0) stringResource(R.string.transfer_send_digits_wrong) else null,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                )
            }

            is SendTransferPhase.Sending -> {
                ProgressPanel(message = stringResource(R.string.transfer_send_sending), bytes = phase.bytes)
                KeepOpenNote()
            }

            is SendTransferPhase.WaitingForNewPhone -> {
                ProgressPanel(stringResource(R.string.transfer_send_waiting))
                KeepOpenNote()
            }

            is SendTransferPhase.ClosingWhistles -> ProgressPanel(stringResource(R.string.transfer_send_closing_whistles))

            is SendTransferPhase.Erasing -> ProgressPanel(stringResource(R.string.transfer_send_erasing))

            is SendTransferPhase.Done -> {
                Text(
                    text = stringResource(R.string.transfer_send_done_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Text(
                    text = stringResource(R.string.transfer_send_done_message),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = SettingsDefaults.SECONDARY_ALPHA),
                )
            }

            is SendTransferPhase.Failed -> ErrorLine(stringResource(phase.failure.messageRes()))
        }
    }
}

private const val SAS_LENGTH = 6

private fun SendFailure.messageRes(): Int = when (this) {
    is SendFailure.Transfer -> failure.messageRes()
    SendFailure.Archive -> R.string.transfer_error_archive
    SendFailure.NoAcknowledgement -> R.string.transfer_error_no_ack
    SendFailure.RetireFailed -> R.string.transfer_error_retire
}

@Composable
private fun ExplainerLine(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onBackground,
    )
}

@Composable
private fun KeepOpenNote() {
    Text(
        text = stringResource(R.string.transfer_send_keep_open),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onBackground.copy(alpha = SettingsDefaults.SECONDARY_ALPHA),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun CancelButton(onClick: () -> Unit) {
    FlatButton(
        text = stringResource(R.string.backup_action_cancel),
        onClick = onClick,
        fillMaxWidth = true,
        size = ButtonSize.Medium,
    )
}

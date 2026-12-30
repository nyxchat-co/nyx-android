package com.nyx.nyxchat.ui.window.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.ModalFrame
import com.nyx.nyxchat.ui.duress.DuressPinEvent
import com.nyx.nyxchat.ui.duress.DuressPinOffSheet
import com.nyx.nyxchat.ui.duress.DuressPinStep
import com.nyx.nyxchat.ui.duress.DuressPinViewModel
import com.nyx.nyxchat.ui.duress.messageRes
import com.nyx.nyxchat.ui.hidden.HiddenCodeEvent
import com.nyx.nyxchat.ui.hidden.HiddenCodeViewModel
import com.nyx.nyxchat.ui.hidden.RemoveSecretCodeDialog
import com.nyx.nyxchat.ui.hidden.SecretCodeForm
import com.nyx.nyxchat.ui.pinsetup.ChangePinEvent
import com.nyx.nyxchat.ui.pinsetup.ChangePinStep
import com.nyx.nyxchat.ui.pinsetup.ChangePinViewModel
import com.nyx.nyxchat.ui.pinsetup.messageRes
import com.nyx.nyxchat.ui.pinsetup.subtitleRes
import com.nyx.nyxchat.ui.pinsetup.titleRes
import com.nyx.nyxchat.ui.security.PinStepUpHost
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.window.PinPanel

@Composable
internal fun ChangePinPanel(viewModel: ChangePinViewModel, onClose: () -> Unit) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var duressCleared by remember { mutableStateOf(false) }
    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                // A duress PIN that a PIN change turned off is told before the panel leaves
                is ChangePinEvent.Completed -> if (event.duressPinCleared) duressCleared = true else onClose()
            }
        }
    }
    LaunchedEffect(state.shouldVibrate) { if (state.shouldVibrate) viewModel.onVibrateHandled() }

    if (duressCleared) {
        DuressPinOffSheet(onDone = onClose, onDismiss = onClose)
        return
    }
    PinPanel(
        title = stringResource(state.step.titleRes()),
        subtitle = stringResource(state.step.subtitleRes()),
        enteredPin = state.enteredPin,
        isError = state.isError,
        message = state.error?.let { stringResource(it.messageRes()) }
            ?: stringResource(R.string.change_pin_confirm_instruction).takeIf { state.step == ChangePinStep.CONFIRM_NEW },
        onDigit = viewModel::onDigitPressed,
        onBackspace = viewModel::onBackspacePressed,
        onDismiss = onClose,
        shake = state.shouldShake,
        onShakeHandled = viewModel::onShakeHandled,
    )
}

@Composable
internal fun DuressPinPanel(viewModel: DuressPinViewModel, onClose: () -> Unit) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                DuressPinEvent.Close -> onClose()
            }
        }
    }
    LaunchedEffect(state.shouldVibrate) { if (state.shouldVibrate) viewModel.onVibrateHandled() }
    PinStepUpHost(viewModel.stepUp, subtitle = stringResource(R.string.duress_pin_step_up_subtitle))
    if (!state.unlocked) return

    PinPanel(
        title = stringResource(R.string.duress_pin_title),
        subtitle = stringResource(R.string.desktop_duress_explainer),
        enteredPin = state.enteredPin,
        isError = state.isError,
        message = state.error?.let { stringResource(it.messageRes()) } ?: when {
            state.step == DuressPinStep.CONFIRM -> stringResource(R.string.change_pin_confirm_instruction)
            state.isSet -> stringResource(R.string.duress_pin_status_on)
            else -> null
        },
        onDigit = viewModel::onDigitPressed,
        onBackspace = viewModel::onBackspacePressed,
        onDismiss = onClose,
        shake = state.shouldShake,
        onShakeHandled = viewModel::onShakeHandled,
        action = {
            if (state.isSet && state.step == DuressPinStep.ENTER) {
                FlatButton(
                    text = stringResource(R.string.duress_pin_turn_off),
                    onClick = viewModel::onTurnOffClicked,
                    size = ButtonSize.Window,
                    enabled = !state.isLoading,
                )
            }
        },
    )
}

@Composable
internal fun SecretCodePanel(viewModel: HiddenCodeViewModel, onClose: () -> Unit) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var confirmingRemoval by remember { mutableStateOf(false) }
    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                HiddenCodeEvent.Close -> onClose()
            }
        }
    }
    PinStepUpHost(viewModel.stepUp, subtitle = stringResource(R.string.secret_code_step_up_subtitle))
    if (!state.unlocked) return

    ModalFrame(onDismiss = onClose, scrolls = false) {
        Column(Modifier.fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (state.isSet) {
                Text(stringResource(R.string.secret_code_status_set), style = MaterialTheme.typography.bodyMedium, color = NyxTheme.colors.content)
            }
            SecretCodeForm(
                error = state.error,
                onSubmit = viewModel::onSubmit,
                modifier = Modifier.weight(1f, fill = false).fillMaxWidth(),
                onCancel = onClose,
                isSaving = state.isSaving,
            )
            if (state.isSet) {
                FlatButton(
                    text = stringResource(R.string.secret_code_remove),
                    onClick = { if (!state.isSaving) confirmingRemoval = true },
                    size = ButtonSize.Window,
                )
            }
        }
    }

    if (confirmingRemoval) {
        RemoveSecretCodeDialog(
            onConfirm = {
                confirmingRemoval = false
                viewModel.onRemoveConfirmed()
            },
            onDismiss = { confirmingRemoval = false },
        )
    }
}

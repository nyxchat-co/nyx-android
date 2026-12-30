package com.nyx.nyxchat.ui.duress

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.components.PinBackButton
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.pinsetup.PinSetupContent
import com.nyx.nyxchat.ui.security.PinStepUpHost

/**
 * Settings -> Security -> Duress PIN.
 *
 * Opens on the PIN step-up and draws nothing else until it passes. Then it renders the same
 * [PinSetupContent] as the change-PIN flow: the duress PIN is typed the same way the PIN is, so
 * the login cannot tell them apart. While one is set, the status line says so and "Turn off" removes it.
 */
@Composable
fun DuressPinScreen(
    navigationHandler: NavigationHandler,
    modifier: Modifier = Modifier,
    viewModel: DuressPinViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        viewModel.events.collect { event ->
            when (event) {
                DuressPinEvent.Close -> navigationHandler.navigateUp()
            }
        }
    }

    PinStepUpHost(viewModel.stepUp, subtitle = stringResource(R.string.duress_pin_step_up_subtitle))

    if (!uiState.unlocked) {
        Box(modifier = modifier.fillMaxSize().background(MaterialTheme.colorScheme.background))
        return
    }

    PinSetupContent(
        modifier = modifier,
        title = stringResource(R.string.duress_pin_title),
        subtitle = stringResource(R.string.duress_pin_explainer) + "\n\n" + stringResource(R.string.duress_pin_biometric_note),
        enteredPin = uiState.enteredPin,
        isError = uiState.isError,
        errorMessage = uiState.error?.let { stringResource(it.messageRes()) },
        statusMessage = when {
            uiState.step == DuressPinStep.CONFIRM -> stringResource(R.string.change_pin_confirm_instruction)
            uiState.isSet -> stringResource(R.string.duress_pin_status_on)
            else -> null
        },
        shouldShake = uiState.shouldShake,
        onShakeHandled = viewModel::onShakeHandled,
        shouldVibrate = uiState.shouldVibrate,
        onVibrateHandled = viewModel::onVibrateHandled,
        onDigitPressed = viewModel::onDigitPressed,
        onBackspacePressed = viewModel::onBackspacePressed,
        topBar = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PinBackButton(onClick = navigationHandler::navigateUp)
                if (uiState.isSet && uiState.step == DuressPinStep.ENTER) {
                    TextButton(onClick = viewModel::onTurnOffClicked, enabled = !uiState.isLoading) {
                        Text(
                            text = stringResource(R.string.duress_pin_turn_off),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                    }
                }
            }
        },
    )
}

@StringRes
internal fun DuressPinError.messageRes(): Int = when (this) {
    DuressPinError.MISMATCH -> R.string.change_pin_error_mismatch
    DuressPinError.SAME_AS_PIN -> R.string.duress_pin_error_same_as_pin
    DuressPinError.INVALID -> R.string.change_pin_error_invalid
    DuressPinError.FAILED -> R.string.change_pin_error_failed
}

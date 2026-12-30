package com.nyx.nyxchat.ui.pinsetup

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.components.PinBackButton
import com.nyx.nyxchat.ui.duress.DuressPinOffSheet
import com.nyx.nyxchat.ui.navigation.NavigationHandler

/**
 * Settings → Security → Change PIN.
 *
 * Renders the same [PinSetupContent] as onboarding, driven by [ChangePinViewModel] instead of
 * [PinSetupViewModel]. The two flows share pixels, not rules: onboarding writes into the
 * temporary setup store and force-marches the user to the biometrics screen with the back
 * button disabled, whereas this one re-verifies the current PIN, writes through
 * `SecurityRepository`, and is freely abandonable — backing out of a PIN change must always be
 * allowed, or a user who opened it by accident is trapped behind a keypad.
 */
@Composable
fun ChangePinScreen(
    navigationHandler: NavigationHandler,
    modifier: Modifier = Modifier,
    viewModel: ChangePinViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    var showDuressCleared by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        viewModel.events.collect { event ->
            when (event) {
                is ChangePinEvent.Completed ->
                    // A duress PIN that a PIN change turned off is told before the screen leaves
                    if (event.duressPinCleared) showDuressCleared = true else navigationHandler.navigateUp()
            }
        }
    }

    PinSetupContent(
        modifier = modifier,
        title = stringResource(uiState.step.titleRes()),
        subtitle = stringResource(uiState.step.subtitleRes()),
        enteredPin = uiState.enteredPin,
        isError = uiState.isError,
        errorMessage = uiState.error?.let { stringResource(it.messageRes()) },
        statusMessage = if (uiState.step == ChangePinStep.CONFIRM_NEW) stringResource(R.string.change_pin_confirm_instruction) else null,
        shouldShake = uiState.shouldShake,
        onShakeHandled = viewModel::onShakeHandled,
        shouldVibrate = uiState.shouldVibrate,
        onVibrateHandled = viewModel::onVibrateHandled,
        onDigitPressed = viewModel::onDigitPressed,
        onBackspacePressed = viewModel::onBackspacePressed,
        topBar = { PinBackButton(onClick = navigationHandler::navigateUp) },
    )

    if (showDuressCleared) {
        val leave = {
            showDuressCleared = false
            navigationHandler.navigateUp()
        }
        DuressPinOffSheet(onDone = leave, onDismiss = leave)
    }
}

@StringRes
internal fun ChangePinStep.titleRes(): Int = when (this) {
    ChangePinStep.VERIFY_CURRENT -> R.string.change_pin_verify_title
    ChangePinStep.ENTER_NEW, ChangePinStep.CONFIRM_NEW -> R.string.change_pin_new_title
}

@StringRes
internal fun ChangePinStep.subtitleRes(): Int = when (this) {
    ChangePinStep.VERIFY_CURRENT -> R.string.change_pin_verify_subtitle
    ChangePinStep.ENTER_NEW, ChangePinStep.CONFIRM_NEW -> R.string.change_pin_new_subtitle
}

@StringRes
internal fun ChangePinError.messageRes(): Int = when (this) {
    ChangePinError.INCORRECT_CURRENT -> R.string.change_pin_error_incorrect
    ChangePinError.MISMATCH -> R.string.change_pin_error_mismatch
    ChangePinError.SAME_AS_CURRENT -> R.string.change_pin_error_same_as_current
    ChangePinError.INVALID -> R.string.change_pin_error_invalid
    ChangePinError.LOCKED_OUT -> R.string.change_pin_error_locked_out
    ChangePinError.FAILED -> R.string.change_pin_error_failed
}

package com.nyx.nyxchat.ui.pinsetup

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.components.BottomSheetModal
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.PinBackButton
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.NyxTheme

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
        BottomSheetModal(
            title = "",
            onDismiss = {
                showDuressCleared = false
                navigationHandler.navigateUp()
            },
        ) {
            Text(
                text = stringResource(R.string.change_pin_duress_cleared),
                color = NyxTheme.colors.content,
                modifier = Modifier.padding(horizontal = 8.dp),
            )
            GlassButton(
                text = stringResource(R.string.backup_action_done),
                onClick = {
                    showDuressCleared = false
                    navigationHandler.navigateUp()
                },
                modifier = Modifier.align(Alignment.End),
                icon = null,
                size = ButtonSize.Medium,
            )
        }
    }
}

@StringRes
private fun ChangePinStep.titleRes(): Int = when (this) {
    ChangePinStep.VERIFY_CURRENT -> R.string.change_pin_verify_title
    ChangePinStep.ENTER_NEW, ChangePinStep.CONFIRM_NEW -> R.string.change_pin_new_title
}

@StringRes
private fun ChangePinStep.subtitleRes(): Int = when (this) {
    ChangePinStep.VERIFY_CURRENT -> R.string.change_pin_verify_subtitle
    ChangePinStep.ENTER_NEW, ChangePinStep.CONFIRM_NEW -> R.string.change_pin_new_subtitle
}

@StringRes
private fun ChangePinError.messageRes(): Int = when (this) {
    ChangePinError.INCORRECT_CURRENT -> R.string.change_pin_error_incorrect
    ChangePinError.MISMATCH -> R.string.change_pin_error_mismatch
    ChangePinError.SAME_AS_CURRENT -> R.string.change_pin_error_same_as_current
    ChangePinError.INVALID -> R.string.change_pin_error_invalid
    ChangePinError.LOCKED_OUT -> R.string.change_pin_error_locked_out
    ChangePinError.FAILED -> R.string.change_pin_error_failed
}

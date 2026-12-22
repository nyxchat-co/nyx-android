package com.nyx.nyxchat.ui.pinsetup

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.components.PinBackButton
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.platform.BackHandler

/**
 * Onboarding step 1: choose the PIN that will unlock the app.
 *
 * The keypad, indicators, shake and haptic all live in [PinSetupContent], which the Settings
 * change-PIN flow ([ChangePinScreen]) renders too. What stays here is what is specific to
 * onboarding: the destination after success, and back (arrow and system), which steps from the
 * confirmation to the first PIN and from there leaves to the previous screen.
 */
@Composable
fun PinSetupScreen(
    navigationHandler: NavigationHandler,
    modifier: Modifier = Modifier,
    viewModel: PinSetupViewModel = hiltViewModel(),
    routeViewModel: PostPinRouteViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    // Navigate when PIN is saved
    LaunchedEffect(uiState.pinSaved) {
        if (uiState.pinSaved) {
            // A restore chosen on Welcome goes on to the restore screen, past the profile steps.
            val restoring = routeViewModel.isRestore
            navigationHandler.navigate(routeViewModel.nextRoute()) {
                if (restoring) popUpTo(Destinations.PIN_CODE_SET_UP) { inclusive = true }
            }
        }
    }

    val goBack = { if (!viewModel.onBackPressed()) navigationHandler.navigateUp() }
    BackHandler(onBack = goBack)

    PinSetupContent(
        modifier = modifier,
        title = stringResource(R.string.pin_setup_main_title),
        subtitle = stringResource(R.string.pin_setup_main_description),
        enteredPin = uiState.enteredPin,
        isError = uiState.isError,
        errorMessage = stringResource(if (uiState.saveFailed) R.string.pin_setup_save_failed else R.string.pin_setup_mismatch_error),
        statusMessage = if (uiState.isConfirmationStep) stringResource(R.string.pin_setup_confirm_instruction) else null,
        shouldShake = uiState.shouldTriggerShakeAnimation,
        onShakeHandled = viewModel::onShakeAnimationHandled,
        shouldVibrate = uiState.shouldTriggerHapticFeedback,
        onVibrateHandled = viewModel::onHapticFeedbackHandled,
        onDigitPressed = viewModel::onDigitPressed,
        onBackspacePressed = viewModel::onBackspacePressed,
        topBar = { PinBackButton(onClick = goBack) },
    )
}

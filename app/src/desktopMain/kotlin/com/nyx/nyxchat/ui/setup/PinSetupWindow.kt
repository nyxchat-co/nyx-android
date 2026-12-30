package com.nyx.nyxchat.ui.setup

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.keyframes
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.components.rememberMotionReduced
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.pinsetup.PinSetupUiState
import com.nyx.nyxchat.ui.pinsetup.PinSetupViewModel
import com.nyx.nyxchat.ui.pinsetup.PostPinRouteViewModel
import com.nyx.nyxchat.ui.theme.NyxTheme

private const val SHAKE_MILLIS = 400

/** Setup on a computer: the PIN is typed on the keyboard, twice. */
@Composable
fun PinSetupWindow(
    navigationHandler: NavigationHandler,
    viewModel: PinSetupViewModel = hiltViewModel(),
    routeViewModel: PostPinRouteViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(state.pinSaved) {
        if (state.pinSaved) {
            navigationHandler.navigate(routeViewModel.nextRoute()) { popUpTo(Destinations.PIN_CODE_SET_UP) { inclusive = true } }
        }
    }
    PinSetupWindowContent(
        state = state,
        onDigit = viewModel::onDigitPressed,
        onBackspace = viewModel::onBackspacePressed,
        onShakeHandled = viewModel::onShakeAnimationHandled,
        onBack = { if (!viewModel.onBackPressed()) navigationHandler.navigateUp() },
    )
}

@Composable
fun PinSetupWindowContent(
    state: PinSetupUiState,
    onDigit: (String) -> Unit,
    onBackspace: () -> Unit,
    onShakeHandled: () -> Unit,
    onBack: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }

    // A key held down repeats: it types one digit, or it would fill the PIN and confirm it too
    var held by remember { mutableStateOf<Key?>(null) }

    // The state drops a mismatch once it has emptied the boxes; the reason stays until the next digit
    var mismatch by remember { mutableStateOf(false) }
    LaunchedEffect(state.isError, state.enteredPin) {
        when {
            state.isError -> mismatch = !state.saveFailed
            state.enteredPin.isNotEmpty() -> mismatch = false
        }
    }
    val message = when {
        state.saveFailed -> stringResource(R.string.pin_setup_save_failed)
        mismatch -> stringResource(R.string.pin_setup_mismatch_error)
        else -> ""
    }

    val shake = remember { Animatable(0f) }
    val still = rememberMotionReduced()
    LaunchedEffect(state.shouldTriggerShakeAnimation) {
        if (!state.shouldTriggerShakeAnimation) return@LaunchedEffect
        if (!still) {
            shake.animateTo(
                0f,
                keyframes {
                    durationMillis = SHAKE_MILLIS
                    -10f at 50
                    10f at 100
                    -10f at 150
                    10f at 200
                    -10f at 250
                },
            )
        }
        onShakeHandled()
    }

    SetupFrame(
        modifier = Modifier
            .pointerInput(focus) { detectTapGestures { focus.requestFocus() } }
            .onKeyEvent { event ->
                if (event.type == KeyEventType.KeyUp && event.key == held) held = null
                if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                val repeated = event.key == held
                held = event.key
                if (repeated && event.key != Key.Backspace) return@onKeyEvent true
                val digit = event.pinDigit()
                when {
                    digit != null -> onDigit(digit)
                    event.key == Key.Backspace -> onBackspace()
                    event.key == Key.Escape -> onBack()
                    else -> return@onKeyEvent false
                }
                true
            },
        footer = {
            SetupTextButton(
                text = stringResource(R.string.content_desc_back),
                onClick = {
                    onBack()
                    // The click took the focus, and Enter would press Back again
                    focus.requestFocus()
                },
                leading = NyxIcons.ChevronLeft,
            )
        },
    ) {
        // In here, as the frame composes its content after the rest of the step
        LaunchedEffect(Unit) { focus.requestFocus() }
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(32.dp)) {
            if (state.isConfirmationStep) {
                SetupHeading(stringResource(R.string.pin_setup_confirm_instruction), stringResource(R.string.desktop_setup_pin_again), textWidth = 340.dp)
            } else {
                SetupHeading(stringResource(R.string.pin_setup_main_title), stringResource(R.string.pin_setup_main_description), textWidth = 340.dp)
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                PinBoxes(
                    enteredPin = state.enteredPin,
                    isError = state.isError,
                    focused = focused,
                    modifier = Modifier
                        .offset { IntOffset(shake.value.dp.roundToPx(), 0) }
                        .focusRequester(focus)
                        .onFocusChanged { focused = it.isFocused }
                        .focusable(),
                )
                Text(
                    text = message,
                    style = SetupCaption,
                    color = NyxTheme.colors.errorTextSoft,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.heightIn(min = 20.dp).semantics { liveRegion = LiveRegionMode.Assertive },
                )
            }
        }
    }
}

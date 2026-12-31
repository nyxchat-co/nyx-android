package com.nyx.nyxchat.ui.login

import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.auth.model.PinPolicy
import com.nyx.nyxchat.ui.chat.formatPlaybackTime
import com.nyx.nyxchat.ui.components.InfoModal
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.setup.PinBoxes
import com.nyx.nyxchat.ui.setup.SetupCaption
import com.nyx.nyxchat.ui.setup.SetupFrame
import com.nyx.nyxchat.ui.setup.SetupHeading
import com.nyx.nyxchat.ui.setup.rememberPinKeys
import com.nyx.nyxchat.ui.setup.rememberShake
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.tracked

/**
 * The lock screen of a computer: the PIN is typed on the keyboard, and a lockout counts down here. Every lock restarts the
 * app, so nothing is open behind this screen and there is no reason to close it, as the phone does at a lockout.
 */
@Composable
fun LockWindow(navigationHandler: NavigationHandler) {
    LogInScreen(navigationHandler, routeToResume = { null }) { state, viewModel ->
        LockWindowContent(
            state = state,
            greeting = getTimeBasedGreeting(),
            initialPin = viewModel.typedPin,
            onPinChange = viewModel::onPinChange,
            onPinResetHandled = viewModel::onPinResetHandled,
            onWarningDismissed = viewModel::onWrongPinModalDismissed,
        )
    }
}

@Composable
fun LockWindowContent(
    state: LogInUiState,
    greeting: String,
    initialPin: String,
    onPinChange: (String) -> Unit,
    onPinResetHandled: () -> Unit,
    onWarningDismissed: () -> Unit,
) {
    var pin by remember { mutableStateOf(initialPin) }
    LaunchedEffect(state.shouldResetPin) {
        if (state.shouldResetPin) {
            pin = ""
            onPinResetHandled()
        }
    }
    // The refused digits are not held for the length of the lockout
    LaunchedEffect(state.isLockedOut) { if (state.isLockedOut) pin = "" }
    val warned = state.showWrongPinModal && !state.isLockedOut
    val focus = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    val keys = rememberPinKeys(
        onDigit = { digit ->
            if (!state.isLockedOut && pin.length < PinPolicy.LENGTH) {
                pin += digit
                onPinChange(pin)
            }
        },
        onBackspace = {
            if (!state.isLockedOut && pin.isNotEmpty()) {
                pin = pin.dropLast(1)
                onPinChange(pin)
            }
        },
    )
    val wrong = state.errorMessage.isNotEmpty()
    val shake = rememberShake(wrong || warned) {}

    SetupFrame(
        modifier = Modifier
            .blur(if (warned) 20.dp else 0.dp)
            .pointerInput(focus, state.isLockedOut) { detectTapGestures { if (!state.isLockedOut) focus.requestFocus() } }
            .onKeyEvent(keys),
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(32.dp)) {
            Icon(
                painter = painterResource(R.drawable.logo),
                contentDescription = stringResource(R.string.content_desc_nyx_logo),
                modifier = Modifier.size(72.dp),
                tint = NyxTheme.colors.content,
            )
            SetupHeading(greeting, stringResource(if (state.isLockedOut) R.string.desktop_lock_wait else R.string.desktop_lock_subtitle))
            if (state.isLockedOut) {
                // Nothing until the first tick has the time
                if (state.lockoutSeconds > 0) {
                    Text(
                        text = formatPlaybackTime(state.lockoutSeconds * 1000).padStart(5, '0'),
                        style = MaterialTheme.typography.displayLarge.tracked().copy(fontFeatureSettings = "tnum"),
                        color = NyxTheme.colors.content,
                    )
                }
            } else {
                // Here, so the focus comes back after the notice and after a lockout ends
                LaunchedEffect(warned) { if (!warned) focus.requestFocus() }
                Column(
                    modifier = Modifier.padding(vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    PinBoxes(
                        enteredPin = pin,
                        isError = wrong,
                        focused = focused,
                        modifier = shake
                            .focusRequester(focus)
                            .onFocusChanged { focused = it.isFocused }
                            .focusable(),
                        caretInError = true,
                    )
                    Text(
                        text = state.errorMessage,
                        style = SetupCaption,
                        color = NyxTheme.colors.errorTextSoft,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.heightIn(min = 20.dp).semantics { liveRegion = LiveRegionMode.Assertive },
                    )
                }
            }
        }
    }

    InfoModal(
        isVisible = warned,
        blursOwnContent = true,
        title = stringResource(R.string.desktop_lock_warning_title),
        message = stringResource(R.string.desktop_lock_warning_message),
        primaryButtonText = stringResource(R.string.modal_i_understand),
        onPrimaryClick = onWarningDismissed,
        onDismiss = onWarningDismissed,
        isError = true,
    )
}

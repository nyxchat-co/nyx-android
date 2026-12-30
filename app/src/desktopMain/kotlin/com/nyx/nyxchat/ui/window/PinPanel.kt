package com.nyx.nyxchat.ui.window

import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.ModalFrame
import com.nyx.nyxchat.ui.components.WindowActions
import com.nyx.nyxchat.ui.components.WindowTitle
import com.nyx.nyxchat.ui.security.PinStepUpPrompt
import com.nyx.nyxchat.ui.security.PinStepUpUiState
import com.nyx.nyxchat.ui.security.messageRes
import com.nyx.nyxchat.ui.setup.PinBoxes
import com.nyx.nyxchat.ui.setup.rememberPinKeys
import com.nyx.nyxchat.ui.setup.rememberShake
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.NyxTheme

/**
 * A PIN asked in a window: a panel with the boxes of the setup, typed on the keyboard. Escape and Cancel close it through
 * [onDismiss]. [message] stands under the boxes, in the error colour when [isError]; [action] stands before Cancel.
 */
@Composable
internal fun PinPanel(
    title: String,
    subtitle: String,
    enteredPin: String,
    isError: Boolean,
    message: String?,
    onDigit: (String) -> Unit,
    onBackspace: () -> Unit,
    onDismiss: () -> Unit,
    shake: Boolean = false,
    onShakeHandled: () -> Unit = {},
    action: @Composable () -> Unit = {},
) {
    ModalFrame(onDismiss = onDismiss) {
        val focus = remember { FocusRequester() }
        var focused by remember { mutableStateOf(false) }
        val shaking = rememberShake(shake, onShakeHandled)
        LaunchedEffect(Unit) { focus.requestFocus() }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .pointerInput(focus) { detectTapGestures { focus.requestFocus() } }
                .onKeyEvent(rememberPinKeys(onDigit, onBackspace))
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                WindowTitle(title)
                Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = NyxTheme.colors.contentSecondary)
            }
            // The line under the boxes stands in the room between them and the buttons, so they stay put when it shows
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                PinBoxes(
                    enteredPin = enteredPin,
                    isError = isError,
                    focused = focused,
                    modifier = shaking
                        .focusRequester(focus)
                        .onFocusChanged { focused = it.isFocused }
                        .focusable(),
                )
                Text(
                    text = message.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isError) NyxTheme.colors.errorTextSoft else NyxTheme.colors.contentSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(vertical = 4.dp).heightIn(min = 20.dp).semantics { liveRegion = LiveRegionMode.Assertive },
                )
                WindowActions {
                    action()
                    FlatButton(text = stringResource(R.string.button_cancel), onClick = onDismiss, size = ButtonSize.Window)
                }
            }
        }
    }
}

/** The PIN asked again in a window, in place of the phone's full screen keypad. */
@Composable
internal fun PinStepUpPanel(prompt: PinStepUpPrompt, current: PinStepUpUiState, subtitle: String) {
    PinPanel(
        title = stringResource(R.string.pin_step_up_title),
        subtitle = subtitle,
        enteredPin = current.enteredPin,
        isError = current.error != null,
        message = current.error?.let { stringResource(it.messageRes()) },
        onDigit = prompt::onDigitPressed,
        onBackspace = prompt::onBackspacePressed,
        onDismiss = prompt::dismiss,
    )
}

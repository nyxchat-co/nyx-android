package com.nyx.nyxchat.ui.security

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.auth.model.PinPolicy
import com.nyx.nyxchat.domain.auth.usecase.ValidatePinUseCase
import com.nyx.nyxchat.ui.components.PinBackButton
import com.nyx.nyxchat.ui.components.PinEntryBody
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException

/** Why the last PIN typed at a step-up prompt did not open it. */
enum class PinStepUpError {
    INCORRECT,
    LOCKED_OUT,
    FAILED,
}

/** What the step-up prompt shows. The PIN typed so far stays out of [toString]. */
data class PinStepUpUiState(
    val enteredPin: String = "",
    val isLoading: Boolean = false,
    val error: PinStepUpError? = null,
) {
    override fun toString(): String = "PinStepUpUiState(length=${enteredPin.length}, isLoading=$isLoading, error=$error)"
}

/**
 * The PIN re-entry that stands in front of an action that hands the keys to someone else: a backup
 * file, a transfer to another phone, biometrics. Anyone who briefly holds an unlocked phone has
 * the session, so the session is not enough; the PIN has to be typed again for each action.
 *
 * Nothing about the unlock counts toward it: not a PIN typed a second ago at the login, not an
 * earlier step-up. Every [PinStepUpPrompt.require] asks, and the action runs only when the PIN is
 * checked right. The check is [ValidatePinUseCase], the one the login and the change-PIN flow use,
 * so every wrong PIN counts toward the same attempt counter and lockout.
 */
class PinStepUp
@Inject
constructor(
    private val validatePin: ValidatePinUseCase,
) {
    /** A prompt for one screen's view model, running on its [scope]. */
    fun prompt(scope: CoroutineScope): PinStepUpPrompt = PinStepUpPrompt(validatePin, scope)
}

/**
 * The state of one step-up prompt: hidden ([state] null) until [require] asks, then the PIN pad
 * until the PIN is right or the user dismisses it.
 */
class PinStepUpPrompt internal constructor(
    private val validatePin: ValidatePinUseCase,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow<PinStepUpUiState?>(null)
    val state: StateFlow<PinStepUpUiState?> = _state.asStateFlow()

    private var pending: ((String) -> Unit)? = null
    private var onDismissed: (() -> Unit)? = null
    private var job: Job? = null

    /**
     * Shows the prompt. When the PIN typed in it is right, the prompt closes and [action] runs
     * once; [onDismissed] runs when the user closes the prompt without it.
     */
    fun require(onDismissed: () -> Unit = {}, action: () -> Unit) {
        requirePin(onDismissed) { action() }
    }

    /**
     * Like [require], and [action] is handed the PIN that was checked, for an action that has to
     * present it again (the vault re-verifies the PIN at each write). The caller keeps it out of
     * UI state, navigation arguments and logs, and drops it as soon as it can.
     */
    fun requirePin(onDismissed: () -> Unit = {}, action: (String) -> Unit) {
        job?.cancel()
        pending = action
        this.onDismissed = onDismissed
        _state.value = PinStepUpUiState()
    }

    fun onDigitPressed(digit: String) {
        update { state ->
            if (state.isLoading || state.enteredPin.length >= PinPolicy.LENGTH) return@update state
            state.copy(enteredPin = state.enteredPin + digit, error = null)
        }
        val state = _state.value ?: return
        if (state.enteredPin.length == PinPolicy.LENGTH) onSubmit()
    }

    fun onBackspacePressed() {
        update { state -> if (state.isLoading || state.enteredPin.isEmpty()) state else state.copy(enteredPin = state.enteredPin.dropLast(1), error = null) }
    }

    /** Checks the PIN typed. A right one closes the prompt and runs the action, a wrong one clears the pad. */
    fun onSubmit() {
        val state = _state.value ?: return
        if (state.isLoading || state.enteredPin.length != PinPolicy.LENGTH) return
        _state.value = state.copy(isLoading = true, error = null)
        job = scope.launch {
            val result = try {
                validatePin(ValidatePinUseCase.Params(state.enteredPin))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ValidatePinUseCase.Result.Error(ValidatePinUseCase.Result.ErrorType.VALIDATION_ERROR)
            }
            when (result) {
                is ValidatePinUseCase.Result.Success -> {
                    val action = pending
                    pending = null
                    onDismissed = null
                    _state.value = null
                    action?.invoke(state.enteredPin)
                }
                is ValidatePinUseCase.Result.InvalidPin -> reject(PinStepUpError.INCORRECT)
                is ValidatePinUseCase.Result.LockedOut -> reject(PinStepUpError.LOCKED_OUT)
                is ValidatePinUseCase.Result.Error -> reject(PinStepUpError.FAILED)
            }
        }
    }

    /** The user closed the prompt: the action is dropped. */
    fun dismiss() {
        job?.cancel()
        pending = null
        val dismissed = onDismissed
        onDismissed = null
        _state.value = null
        dismissed?.invoke()
    }

    private fun reject(error: PinStepUpError) {
        update { it.copy(enteredPin = "", isLoading = false, error = error) }
    }

    private fun update(change: (PinStepUpUiState) -> PinStepUpUiState) {
        val state = _state.value ?: return
        _state.value = change(state)
    }
}

/** How a window draws the step-up; where it is null, on the phone, the keypad covers the screen. */
internal val LocalPinStepUpPanel = staticCompositionLocalOf<(@Composable (PinStepUpPrompt, PinStepUpUiState, subtitle: String) -> Unit)?> { null }

/**
 * The prompt of [prompt] as a full-screen dialog over the screen that asked, secured like the
 * other dialogs ([SecureDialogWindow]). Draws nothing while the prompt is hidden. [subtitle] says
 * what the PIN is asked for.
 */
@Composable
fun PinStepUpHost(prompt: PinStepUpPrompt, subtitle: String = stringResource(R.string.pin_step_up_subtitle)) {
    val state by prompt.state.collectAsStateWithLifecycle()
    val current = state ?: return
    val panel = LocalPinStepUpPanel.current
    if (panel != null) {
        panel(prompt, current, subtitle)
        return
    }

    Dialog(
        onDismissRequest = prompt::dismiss,
        properties = pinStepUpDialogProperties(),
    ) {
        SecureDialogWindow()
        PinStepUpContent(prompt, current, subtitle)
    }
}

/** The PIN pad of the step-up prompt, on the page colour, below the system bars. */
@Composable
internal fun PinStepUpContent(prompt: PinStepUpPrompt, current: PinStepUpUiState, subtitle: String) {
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        PinEntryBody(
            title = stringResource(R.string.pin_step_up_title),
            subtitle = subtitle,
            enteredPin = current.enteredPin,
            isError = current.error != null,
            onDigitPressed = prompt::onDigitPressed,
            onBackspacePressed = prompt::onBackspacePressed,
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
            errorMessage = current.error?.let { stringResource(it.messageRes()) },
            topBar = { PinBackButton(onClick = prompt::dismiss) },
        )
    }
}

@StringRes
internal fun PinStepUpError.messageRes(): Int = when (this) {
    PinStepUpError.INCORRECT -> R.string.change_pin_error_incorrect
    PinStepUpError.LOCKED_OUT -> R.string.change_pin_error_locked_out
    PinStepUpError.FAILED -> R.string.pin_step_up_error_failed
}

package com.nyx.nyxchat.ui.duress

import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.domain.auth.model.PinPolicy
import com.nyx.nyxchat.domain.security.usecase.ClearDuressPinUseCase
import com.nyx.nyxchat.domain.security.usecase.GetDuressPinStatusUseCase
import com.nyx.nyxchat.domain.security.usecase.SetDuressPinUseCase
import com.nyx.nyxchat.ui.base.BaseViewModel
import com.nyx.nyxchat.ui.components.PIN_DOT_FILL_MILLIS
import com.nyx.nyxchat.ui.security.PinStepUp
import com.nyx.nyxchat.ui.security.PinStepUpPrompt
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import javax.inject.Inject

/** The two passes over the keypad that set a duress PIN. */
enum class DuressPinStep {
    /** Pick the duress PIN. */
    ENTER,

    /** Type it again. */
    CONFIRM,
}

/** Why the last attempt was rejected. Resolved to a localized string by the screen. */
enum class DuressPinError {
    MISMATCH,
    SAME_AS_PIN,
    INVALID,
    FAILED,
}

/**
 * What the duress PIN screen shows. [unlocked] is false until the PIN step-up has passed, and the
 * screen offers nothing before it. The PINs stay out of it: [toString] carries lengths only.
 */
data class DuressPinUiState(
    val unlocked: Boolean = false,
    /** A duress PIN is set, as the vault says after the step-up. */
    val isSet: Boolean = false,
    val step: DuressPinStep = DuressPinStep.ENTER,
    val enteredPin: String = "",
    val isLoading: Boolean = false,
    val error: DuressPinError? = null,
    val shouldShake: Boolean = false,
    val shouldVibrate: Boolean = false,
) {
    val isError: Boolean get() = error != null

    /** Keeps the PIN out of logs, crash reports and state dumps. */
    override fun toString(): String = "DuressPinUiState(unlocked=$unlocked, isSet=$isSet, step=$step, pinLength=${enteredPin.length}, " +
        "isLoading=$isLoading, error=$error)"
}

/** One-shot outcomes of the duress PIN screen. */
sealed interface DuressPinEvent {
    /** The PIN step-up was dismissed: leave the screen. */
    data object Close : DuressPinEvent
}

/**
 * Drives Settings -> Security -> Duress PIN.
 *
 * The screen opens on the PIN step-up ([stepUp]) and offers nothing until it passes. The PIN it
 * checked is kept in a private field, never in [DuressPinUiState] or a saved state, and presented
 * again at each write ([SetDuressPinUseCase], [ClearDuressPinUseCase]), where the vault checks it
 * once more. A write the vault refuses for the PIN (it stopped matching, or the attempts are
 * locked out) starts over at the step-up.
 *
 * Nothing here knows what a duress PIN does when it is typed: that is the one PIN check's job, on
 * every screen alike.
 */
@HiltViewModel
class DuressPinViewModel
@Inject
constructor(
    pinStepUp: PinStepUp,
    private val getDuressPinStatus: GetDuressPinStatusUseCase,
    private val setDuressPin: SetDuressPinUseCase,
    private val clearDuressPin: ClearDuressPinUseCase,
) : BaseViewModel() {
    companion object {
        /** Long enough for the shake to read before the digits reset. */
        private const val ERROR_RESET_DELAY_MS = 500L
    }

    /** The PIN prompt this screen opens on. */
    val stepUp: PinStepUpPrompt = pinStepUp.prompt(viewModelScope)

    private val _uiState = MutableStateFlow(DuressPinUiState())
    val uiState: StateFlow<DuressPinUiState> = _uiState.asStateFlow()

    private val _events = MutableSharedFlow<DuressPinEvent>(
        replay = 0,
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val events: SharedFlow<DuressPinEvent> = _events.asSharedFlow()

    /** The PIN the step-up checked, kept out of [DuressPinUiState] on purpose. */
    private var currentPin: String? = null

    /** The duress PIN between the ENTER and CONFIRM passes. */
    private var pendingPin: String? = null

    init {
        askForPin()
    }

    private fun askForPin() {
        clearSecrets()
        _uiState.update { DuressPinUiState() }
        stepUp.requirePin(onDismissed = { _events.tryEmit(DuressPinEvent.Close) }) { pin ->
            currentPin = pin
            launchWithErrorHandling {
                val isSet = getDuressPinStatus()
                _uiState.update { DuressPinUiState(unlocked = true, isSet = isSet) }
            }
        }
    }

    /** A digit of the keypad. The sixth digit ends the pass. */
    fun onDigitPressed(digit: String) {
        val state = _uiState.value
        if (!state.unlocked || state.isLoading || state.enteredPin.length >= PinPolicy.LENGTH) return

        val entered = state.enteredPin + digit
        _uiState.update { it.copy(enteredPin = entered, error = null) }

        if (entered.length == PinPolicy.LENGTH) {
            onPinComplete(entered)
        }
    }

    fun onBackspacePressed() {
        val state = _uiState.value
        if (!state.unlocked || state.isLoading || state.enteredPin.isEmpty()) return
        _uiState.update { it.copy(enteredPin = it.enteredPin.dropLast(1), error = null) }
    }

    fun onShakeHandled() {
        _uiState.update { it.copy(shouldShake = false) }
    }

    fun onVibrateHandled() {
        _uiState.update { it.copy(shouldVibrate = false) }
    }

    /** "Turn off": the duress PIN is removed, after the vault checks the PIN of the step-up once more. */
    fun onTurnOffClicked() {
        val state = _uiState.value
        val existing = currentPin
        if (!state.unlocked || !state.isSet || state.isLoading || existing == null) return
        launchWithErrorHandling {
            _uiState.update { it.copy(isLoading = true) }
            when (clearDuressPin(ClearDuressPinUseCase.Params(existing))) {
                is ClearDuressPinUseCase.Result.Success -> _uiState.update { it.copy(isLoading = false, isSet = false) }
                is ClearDuressPinUseCase.Result.IncorrectCurrentPin -> askForPin()
                is ClearDuressPinUseCase.Result.Error -> rejectAndReset(DuressPinError.FAILED)
            }
        }
    }

    private fun onPinComplete(pin: String) {
        when (_uiState.value.step) {
            DuressPinStep.ENTER -> {
                pendingPin = pin
                launchWithErrorHandling {
                    // Let the sixth dot finish filling before the screen moves on
                    delay(PIN_DOT_FILL_MILLIS)
                    _uiState.update {
                        if (it.step == DuressPinStep.ENTER && it.enteredPin == pin) {
                            it.copy(step = DuressPinStep.CONFIRM, enteredPin = "", error = null)
                        } else {
                            it
                        }
                    }
                }
            }
            DuressPinStep.CONFIRM -> confirm(pin)
        }
    }

    private fun confirm(pin: String) {
        val duressPin = pendingPin
        val existing = currentPin
        if (duressPin == null || existing == null) {
            // Should not happen: both are set before CONFIRM is reachable. Start over rather than
            // write anything with a half-known state.
            askForPin()
            return
        }

        if (pin != duressPin) {
            launchWithErrorHandling {
                signalRejection(DuressPinError.MISMATCH)
                delay(ERROR_RESET_DELAY_MS)
                backToEnter()
            }
            return
        }

        launchWithErrorHandling {
            _uiState.update { it.copy(isLoading = true) }
            when (setDuressPin(SetDuressPinUseCase.Params(currentPin = existing, duressPin = duressPin))) {
                is SetDuressPinUseCase.Result.Success -> {
                    pendingPin = null
                    _uiState.update { it.copy(isLoading = false, isSet = true, step = DuressPinStep.ENTER, enteredPin = "", error = null) }
                }
                is SetDuressPinUseCase.Result.SameAsPin -> rejectAndBackToEnter(DuressPinError.SAME_AS_PIN)
                is SetDuressPinUseCase.Result.InvalidPin -> rejectAndBackToEnter(DuressPinError.INVALID)
                // The PIN of the step-up stopped matching, or the attempts are locked out: ask again
                is SetDuressPinUseCase.Result.IncorrectCurrentPin -> askForPin()
                is SetDuressPinUseCase.Result.Error -> rejectAndBackToEnter(DuressPinError.FAILED)
            }
        }
    }

    private suspend fun rejectAndBackToEnter(error: DuressPinError) {
        signalRejection(error)
        delay(ERROR_RESET_DELAY_MS)
        backToEnter()
    }

    private fun backToEnter() {
        pendingPin = null
        _uiState.update { it.copy(isLoading = false, step = DuressPinStep.ENTER, enteredPin = "", error = null, shouldShake = false) }
    }

    private suspend fun rejectAndReset(error: DuressPinError) {
        signalRejection(error)
        delay(ERROR_RESET_DELAY_MS)
        _uiState.update { it.copy(isLoading = false, enteredPin = "", error = null, shouldShake = false) }
    }

    private fun signalRejection(error: DuressPinError) {
        _uiState.update { it.copy(isLoading = false, error = error, shouldShake = true, shouldVibrate = true) }
    }

    /**
     * Drops both PINs. Kotlin Strings are immutable, so this releases the reference rather than
     * scrubbing the bytes, which still shortens how long the value is reachable from a heap dump.
     */
    private fun clearSecrets() {
        currentPin = null
        pendingPin = null
    }

    /** Widened to public so a unit test can assert the PINs are dropped. */
    public override fun onCleared() {
        clearSecrets()
        super.onCleared()
    }
}

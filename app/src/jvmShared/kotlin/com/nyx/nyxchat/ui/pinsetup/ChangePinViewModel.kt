package com.nyx.nyxchat.ui.pinsetup

import com.nyx.nyxchat.domain.auth.model.PinPolicy
import com.nyx.nyxchat.domain.auth.usecase.ValidatePinUseCase
import com.nyx.nyxchat.domain.security.usecase.ChangePinUseCase
import com.nyx.nyxchat.ui.base.BaseViewModel
import com.nyx.nyxchat.ui.components.PIN_DOT_FILL_MILLIS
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

/** The three keypad passes that make up a PIN change. */
enum class ChangePinStep {
    /** Prove you are the current owner. */
    VERIFY_CURRENT,

    /** Pick the replacement. */
    ENTER_NEW,

    /** Type the replacement again. */
    CONFIRM_NEW,
}

/** Why the last attempt was rejected. Resolved to a localized string by the screen. */
enum class ChangePinError {
    INCORRECT_CURRENT,
    MISMATCH,
    SAME_AS_CURRENT,
    INVALID,
    LOCKED_OUT,
    FAILED,
}

data class ChangePinUiState(
    val step: ChangePinStep = ChangePinStep.VERIFY_CURRENT,
    val enteredPin: String = "",
    val isLoading: Boolean = false,
    val error: ChangePinError? = null,
    val shouldShake: Boolean = false,
    val shouldVibrate: Boolean = false,
) {
    val isError: Boolean get() = error != null

    /** Keeps the PIN out of logs, crash reports and state dumps. */
    override fun toString(): String = "ChangePinUiState(step=$step, pinLength=${enteredPin.length}, isLoading=$isLoading, error=$error)"
}

/** One-shot outcomes of the change-PIN flow. */
sealed interface ChangePinEvent {
    /**
     * The new PIN is stored; leave the screen. [duressPinCleared] is true when a duress PIN was set:
     * a PIN change always turns it off, and the screen says so before it leaves.
     */
    data class Completed(val duressPinCleared: Boolean) : ChangePinEvent
}

/**
 * Drives the Settings "Change PIN" flow.
 *
 * Three passes over the same keypad: verify the current PIN, enter a new one, confirm it.
 *
 * Two separate checks of the current PIN are deliberate. [ValidatePinUseCase] runs first so the
 * flow cannot even be entered without the current secret, and because it is the path that feeds
 * `PinAttemptManager` — brute-forcing the current PIN through this screen hits the same lockout
 * ladder as the login screen. [ChangePinUseCase] then re-verifies at write time, closing the
 * gap between "verified" and "wrote", which is however long the user spends typing.
 *
 * The current PIN is held in a private field, not in [ChangePinUiState]: UI state is
 * snapshotted into Compose and could be captured by a state inspector or a crash reporter's
 * state dump. [clearSecrets] zeroes it as soon as the flow ends or the ViewModel dies.
 */
@HiltViewModel
class ChangePinViewModel
@Inject
constructor(
    private val validatePinUseCase: ValidatePinUseCase,
    private val changePinUseCase: ChangePinUseCase,
) : BaseViewModel() {
    companion object {
        /** Long enough for the shake to read before the digits reset. */
        private const val ERROR_RESET_DELAY_MS = 500L
    }

    private val _uiState = MutableStateFlow(ChangePinUiState())
    val uiState: StateFlow<ChangePinUiState> = _uiState.asStateFlow()

    private val _events = MutableSharedFlow<ChangePinEvent>(
        replay = 0,
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val events: SharedFlow<ChangePinEvent> = _events.asSharedFlow()

    /** Verified current PIN, kept out of [ChangePinUiState] on purpose. */
    private var currentPin: String? = null

    /** The new PIN between the ENTER_NEW and CONFIRM_NEW passes. */
    private var pendingNewPin: String? = null

    /** A digit of the keypad. The sixth digit ends the pass. */
    fun onDigitPressed(digit: String) {
        val state = _uiState.value
        if (state.isLoading || state.enteredPin.length >= PinPolicy.LENGTH) return

        val entered = state.enteredPin + digit
        _uiState.update { it.copy(enteredPin = entered, error = null) }

        if (entered.length == PinPolicy.LENGTH) {
            onPinComplete(entered)
        }
    }

    fun onBackspacePressed() {
        val state = _uiState.value
        if (state.isLoading || state.enteredPin.isEmpty()) return
        _uiState.update { it.copy(enteredPin = it.enteredPin.dropLast(1), error = null) }
    }

    fun onShakeHandled() {
        _uiState.update { it.copy(shouldShake = false) }
    }

    fun onVibrateHandled() {
        _uiState.update { it.copy(shouldVibrate = false) }
    }

    private fun onPinComplete(pin: String) {
        when (_uiState.value.step) {
            ChangePinStep.VERIFY_CURRENT -> verifyCurrentPin(pin)
            ChangePinStep.ENTER_NEW -> {
                pendingNewPin = pin
                launchWithErrorHandling {
                    // Let the sixth dot finish filling before the screen moves on
                    delay(PIN_DOT_FILL_MILLIS)
                    _uiState.update {
                        if (it.step == ChangePinStep.ENTER_NEW && it.enteredPin == pin) {
                            it.copy(step = ChangePinStep.CONFIRM_NEW, enteredPin = "", error = null)
                        } else {
                            it
                        }
                    }
                }
            }
            ChangePinStep.CONFIRM_NEW -> confirmNewPin(pin)
        }
    }

    private fun verifyCurrentPin(pin: String) {
        launchWithErrorHandling {
            _uiState.update { it.copy(isLoading = true) }

            when (validatePinUseCase(ValidatePinUseCase.Params(pin))) {
                is ValidatePinUseCase.Result.Success -> {
                    currentPin = pin
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            step = ChangePinStep.ENTER_NEW,
                            enteredPin = "",
                            error = null,
                        )
                    }
                }
                is ValidatePinUseCase.Result.InvalidPin -> rejectAndReset(ChangePinError.INCORRECT_CURRENT)
                is ValidatePinUseCase.Result.LockedOut -> rejectAndReset(ChangePinError.LOCKED_OUT)
                // The use case swallows the underlying cause on purpose; surface the generic
                // failure rather than inventing a reason for the user.
                is ValidatePinUseCase.Result.Error -> rejectAndReset(ChangePinError.FAILED)
            }
        }
    }

    private fun confirmNewPin(pin: String) {
        val newPin = pendingNewPin
        val existing = currentPin

        if (newPin == null || existing == null) {
            // Should not happen: both are set before CONFIRM_NEW is reachable. Restart rather
            // than write anything with a half-known state.
            launchWithErrorHandling { restart(ChangePinError.FAILED) }
            return
        }

        if (pin != newPin) {
            // Back to ENTER_NEW, not all the way to VERIFY_CURRENT: the current PIN is still
            // verified, and re-typing it would be busywork.
            launchWithErrorHandling {
                signalRejection(ChangePinError.MISMATCH)
                delay(ERROR_RESET_DELAY_MS)
                pendingNewPin = null
                _uiState.update {
                    it.copy(
                        step = ChangePinStep.ENTER_NEW,
                        enteredPin = "",
                        error = null,
                        shouldShake = false,
                    )
                }
            }
            return
        }

        launchWithErrorHandling {
            _uiState.update { it.copy(isLoading = true) }

            when (val result = changePinUseCase(ChangePinUseCase.Params(currentPin = existing, newPin = newPin))) {
                is ChangePinUseCase.Result.Success -> {
                    clearSecrets()
                    _uiState.update { it.copy(isLoading = false, enteredPin = "", error = null) }
                    _events.tryEmit(ChangePinEvent.Completed(duressPinCleared = result.duressPinCleared))
                }
                is ChangePinUseCase.Result.SameAsCurrentPin -> {
                    pendingNewPin = null
                    backToEnterNew(ChangePinError.SAME_AS_CURRENT)
                }
                is ChangePinUseCase.Result.InvalidNewPin -> {
                    pendingNewPin = null
                    backToEnterNew(ChangePinError.INVALID)
                }
                // The current PIN stopped matching between verify and write. Start over.
                is ChangePinUseCase.Result.IncorrectCurrentPin -> restart(ChangePinError.INCORRECT_CURRENT)
                is ChangePinUseCase.Result.Error -> restart(ChangePinError.FAILED)
            }
        }
    }

    /** Back to the new-PIN pass; the message stays up until the next digit, so a refusal is not silent. */
    private suspend fun backToEnterNew(error: ChangePinError) {
        signalRejection(error)
        delay(ERROR_RESET_DELAY_MS)
        _uiState.update {
            it.copy(
                isLoading = false,
                step = ChangePinStep.ENTER_NEW,
                enteredPin = "",
                shouldShake = false,
            )
        }
    }

    private suspend fun restart(error: ChangePinError) {
        clearSecrets()
        signalRejection(error)
        delay(ERROR_RESET_DELAY_MS)
        _uiState.update { ChangePinUiState(step = ChangePinStep.VERIFY_CURRENT, error = error) }
    }

    private suspend fun rejectAndReset(error: ChangePinError) {
        signalRejection(error)
        delay(ERROR_RESET_DELAY_MS)
        _uiState.update {
            it.copy(isLoading = false, enteredPin = "", shouldShake = false)
        }
    }

    private fun signalRejection(error: ChangePinError) {
        _uiState.update {
            it.copy(
                isLoading = false,
                error = error,
                shouldShake = true,
                shouldVibrate = true,
            )
        }
    }

    /**
     * Drops both PINs.
     *
     * Kotlin Strings are immutable, so this releases the reference rather than scrubbing the
     * bytes — the JVM copy cannot be zeroed the way `CryptoManager` zeroes a `ByteArray`.
     * Releasing promptly still shortens how long the value is reachable from a heap dump.
     */
    private fun clearSecrets() {
        currentPin = null
        pendingNewPin = null
    }

    /**
     * Widened to public so a unit test can assert the secrets really are dropped — the JVM has
     * no other handle on a ViewModel's teardown, and "the PIN is not retained" is exactly the
     * kind of claim that should not go unverified.
     */
    public override fun onCleared() {
        clearSecrets()
        super.onCleared()
    }
}

package com.nyx.nyxchat.ui.pinsetup

import com.nyx.nyxchat.domain.auth.model.PinPolicy
import com.nyx.nyxchat.domain.auth.usecase.SetupPinUseCase
import com.nyx.nyxchat.domain.backup.RecoverInterruptedRestoreUseCase
import com.nyx.nyxchat.ui.base.BaseViewModel
import com.nyx.nyxchat.ui.common.OperationState
import com.nyx.nyxchat.ui.components.PIN_DOT_FILL_MILLIS
import com.nyx.nyxchat.ui.validation.ValidationResult
import com.nyx.nyxchat.ui.validation.ValidationRules
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject

data class PinSetupUiState(
    val isLoading: Boolean = false,
    val pinSaved: Boolean = false,
    /**
     * The PIN matched its confirmation and could not be stored. Set with [isError], it tells that
     * apart from a mismatch: the person typed the PIN right, and the screen says the save failed.
     */
    val saveFailed: Boolean = false,
    val currentPin: String = "",
    val confirmPin: String = "",
    val isConfirmationStep: Boolean = false,
    val isError: Boolean = false,
    val shouldTriggerShakeAnimation: Boolean = false,
    val shouldTriggerHapticFeedback: Boolean = false,
) {
    /** The PIN being typed on this pass: the first, or its confirmation. */
    val enteredPin: String get() = if (isConfirmationStep) confirmPin else currentPin

    /** Keeps the PINs out of logs, crash reports and state dumps. */
    override fun toString(): String = "PinSetupUiState(isLoading=$isLoading, pinSaved=$pinSaved, isConfirmationStep=$isConfirmationStep, " +
        "isError=$isError, pinLength=${currentPin.length}, confirmLength=${confirmPin.length})"
}

/**
 * ViewModel for PIN setup screen following clean architecture patterns.
 *
 * Handles all business logic for:
 * - PIN entry and validation
 * - PIN confirmation flow
 * - Error states and animations
 * - Save PIN operation
 */
@HiltViewModel
class PinSetupViewModel
@Inject
constructor(
    private val setupPinUseCase: SetupPinUseCase,
    private val recoverInterruptedRestore: RecoverInterruptedRestoreUseCase,
) : BaseViewModel() {
    private val _uiState = MutableStateFlow(PinSetupUiState())
    val uiState: StateFlow<PinSetupUiState> = _uiState.asStateFlow()

    private val _savePinState = MutableStateFlow<OperationState<Unit>>(OperationState.Idle)
    val savePinState: StateFlow<OperationState<Unit>> = _savePinState.asStateFlow()

    /** Handles adding a digit to the current PIN. The sixth digit moves on to the confirmation, or checks it. */
    fun onDigitPressed(digit: String) {
        val currentState = clearSaveFailure()

        if (currentState.isConfirmationStep) {
            if (currentState.confirmPin.length < PinPolicy.LENGTH) {
                val newConfirmPin = currentState.confirmPin + digit
                _uiState.value = currentState.copy(confirmPin = newConfirmPin)

                if (newConfirmPin.length == PinPolicy.LENGTH) {
                    handleConfirmationComplete()
                }
            }
        } else {
            if (currentState.currentPin.length < PinPolicy.LENGTH) {
                val newPin = currentState.currentPin + digit
                _uiState.value = currentState.copy(currentPin = newPin)

                if (newPin.length == PinPolicy.LENGTH) {
                    launchWithErrorHandling {
                        // Let the sixth dot finish filling before the screen moves on
                        delay(PIN_DOT_FILL_MILLIS)
                        val state = _uiState.value
                        if (!state.isConfirmationStep && state.currentPin == newPin) {
                            _uiState.value = state.copy(isConfirmationStep = true)
                        }
                    }
                }
            }
        }
    }

    /**
     * Handles backspace/delete operation.
     */
    fun onBackspacePressed() {
        val currentState = clearSaveFailure()

        if (currentState.isConfirmationStep) {
            if (currentState.confirmPin.isNotEmpty()) {
                _uiState.value =
                    currentState.copy(
                        confirmPin = currentState.confirmPin.dropLast(1),
                    )
            }
        } else {
            if (currentState.currentPin.isNotEmpty()) {
                _uiState.value =
                    currentState.copy(
                        currentPin = currentState.currentPin.dropLast(1),
                    )
            }
        }
    }

    /**
     * Back on the confirmation returns to the first PIN with both entries cleared and returns true.
     * On the first step it returns false: the caller leaves the screen.
     */
    fun onBackPressed(): Boolean {
        if (!_uiState.value.isConfirmationStep) return false
        resetPinEntry()
        return true
    }

    /**
     * Handles completion of confirmation PIN entry.
     */
    private fun handleConfirmationComplete() {
        launchWithErrorHandling {
            val currentState = _uiState.value

            if (currentState.confirmPin == currentState.currentPin) {
                // PINs match - save the PIN
                _uiState.value = currentState.copy(isError = false)
                delay(500) // Brief delay for user feedback
                savePin(currentState.currentPin)
            } else {
                // PINs don't match - trigger error state
                _uiState.value =
                    currentState.copy(
                        isError = true,
                        shouldTriggerShakeAnimation = true,
                        shouldTriggerHapticFeedback = true,
                    )

                // Reset after error animation
                delay(500)
                resetPinEntry()
            }
        }
    }

    /**
     * Resets PIN entry to initial state after error.
     */
    private fun resetPinEntry() {
        _uiState.value =
            _uiState.value.copy(
                currentPin = "",
                confirmPin = "",
                isConfirmationStep = false,
                isError = false,
                shouldTriggerShakeAnimation = false,
                shouldTriggerHapticFeedback = false,
            )
    }

    /**
     * Saves the PIN using the domain layer. A save that fails keeps the first PIN, empties the
     * confirmation and says so ([PinSetupUiState.saveFailed]): typing the confirmation again tries
     * the save again.
     */
    private fun savePin(pin: String) {
        // Validate PIN first
        val validationResult = ValidationRules.validatePin(pin)
        if (validationResult is ValidationResult.Invalid) {
            handleError(validationResult.error)
            resetPinEntry()
            return
        }

        launchWithErrorHandling(onError = { markSaveFailed(OperationState.Error("Failed to save PIN")) }) {
            _uiState.value = _uiState.value.copy(isLoading = true, saveFailed = false)
            _savePinState.value = OperationState.Loading

            when (val result = setupPinUseCase(SetupPinUseCase.Params(pin))) {
                is SetupPinUseCase.Result.Success -> {
                    // The PIN opened the key gate: wipe what an interrupted restore left behind
                    // before onboarding goes on. It never throws and never blocks the PIN.
                    recoverInterruptedRestore()
                    _uiState.value =
                        _uiState.value.copy(
                            isLoading = false,
                            pinSaved = true,
                        )
                    _savePinState.value = OperationState.Success(Unit)
                }
                is SetupPinUseCase.Result.Error -> markSaveFailed(OperationState.Error(result.message))
            }
        }
    }

    private fun markSaveFailed(state: OperationState.Error) {
        _uiState.value =
            _uiState.value.copy(
                isLoading = false,
                isError = true,
                saveFailed = true,
                confirmPin = "",
            )
        _savePinState.value = state
    }

    /** The next input after a failed save starts a new try: the message goes, and the state as it now stands is returned. */
    private fun clearSaveFailure(): PinSetupUiState {
        val state = _uiState.value
        if (!state.saveFailed) return state
        return state.copy(isError = false, saveFailed = false).also { _uiState.value = it }
    }

    /**
     * Marks shake animation as handled.
     */
    fun onShakeAnimationHandled() {
        _uiState.value = _uiState.value.copy(shouldTriggerShakeAnimation = false)
    }

    /**
     * Marks haptic feedback as handled.
     */
    fun onHapticFeedbackHandled() {
        _uiState.value = _uiState.value.copy(shouldTriggerHapticFeedback = false)
    }

    /**
     * Clears any UI-specific errors.
     */
    fun clearUiError() {
        clearError() // Clear BaseViewModel error
        _uiState.value =
            _uiState.value.copy(
                saveFailed = false,
                isError = false,
            )
    }
}

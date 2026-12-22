package com.nyx.nyxchat.ui.hidden

import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.domain.hidden.HiddenCodePolicy
import com.nyx.nyxchat.domain.hidden.usecase.IsHiddenCodeSetUseCase
import com.nyx.nyxchat.domain.hidden.usecase.RemoveHiddenCodeUseCase
import com.nyx.nyxchat.domain.hidden.usecase.SetHiddenCodeUseCase
import com.nyx.nyxchat.ui.base.BaseViewModel
import com.nyx.nyxchat.ui.security.PinStepUp
import com.nyx.nyxchat.ui.security.PinStepUpPrompt
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException

/**
 * What the secret code screen shows. [unlocked] is false until the PIN step-up has passed, and the
 * screen draws nothing else until then. The code itself is never part of it.
 */
data class HiddenCodeUiState(
    val unlocked: Boolean = false,
    /** A code is set already; saving replaces it. */
    val isSet: Boolean = false,
    val error: SecretCodeError? = null,
    val isSaving: Boolean = false,
)

sealed interface HiddenCodeEvent {
    /** Leave the screen: the PIN prompt was closed, or the code was saved. */
    data object Close : HiddenCodeEvent
}

/**
 * Settings -> Security -> Secret code.
 *
 * Opens on the PIN step-up ([stepUp]): the PIN is the authority to set or replace the code. Then it
 * takes the code twice and saves it; hiding a conversation with no code set sets one through the
 * same use case. A code that is set can be removed, which unhides every hidden chat.
 */
@HiltViewModel
class HiddenCodeViewModel @Inject constructor(
    private val isHiddenCodeSet: IsHiddenCodeSetUseCase,
    private val setHiddenCode: SetHiddenCodeUseCase,
    private val removeHiddenCode: RemoveHiddenCodeUseCase,
    pinStepUp: PinStepUp,
) : BaseViewModel() {

    /** The PIN prompt this screen opens on. */
    val stepUp: PinStepUpPrompt = pinStepUp.prompt(viewModelScope)

    private val _uiState = MutableStateFlow(HiddenCodeUiState())
    val uiState: StateFlow<HiddenCodeUiState> = _uiState.asStateFlow()

    private val _events = MutableSharedFlow<HiddenCodeEvent>(
        replay = 0,
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val events: SharedFlow<HiddenCodeEvent> = _events.asSharedFlow()

    init {
        stepUp.require(onDismissed = { _events.tryEmit(HiddenCodeEvent.Close) }) {
            viewModelScope.launch {
                val isSet = try {
                    isHiddenCodeSet()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    false
                }
                _uiState.update { it.copy(unlocked = true, isSet = isSet) }
            }
        }
    }

    /** Saves the two entries as the secret code, or says why not. */
    fun onSubmit(code: String, repeat: String) {
        val state = _uiState.value
        if (!state.unlocked || state.isSaving) return
        if (!HiddenCodePolicy.isValid(code)) return fail(SecretCodeError.INVALID)
        if (code != repeat) return fail(SecretCodeError.MISMATCH)
        _uiState.update { it.copy(isSaving = true, error = null) }
        viewModelScope.launch {
            try {
                setHiddenCode(code)
                _events.tryEmit(HiddenCodeEvent.Close)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "The secret code was not saved: ${e.javaClass.simpleName}")
                fail(SecretCodeError.FAILED)
            }
        }
    }

    /** The removal was confirmed: the code goes and every hidden chat comes back to the list. */
    fun onRemoveConfirmed() {
        val state = _uiState.value
        if (!state.unlocked || !state.isSet || state.isSaving) return
        _uiState.update { it.copy(isSaving = true, error = null) }
        viewModelScope.launch {
            try {
                removeHiddenCode()
                _events.tryEmit(HiddenCodeEvent.Close)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "The secret code was not removed: ${e.javaClass.simpleName}")
                fail(SecretCodeError.REMOVE_FAILED)
            }
        }
    }

    private fun fail(error: SecretCodeError) {
        _uiState.update { it.copy(error = error, isSaving = false) }
    }

    private companion object {
        const val TAG = "HiddenCodeViewModel"
    }
}

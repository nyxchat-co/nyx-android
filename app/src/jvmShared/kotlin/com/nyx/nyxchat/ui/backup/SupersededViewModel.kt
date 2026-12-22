package com.nyx.nyxchat.ui.backup

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.domain.transfer.RetireDeviceUseCase
import com.nyx.nyxchat.domain.transfer.usecase.ObserveAccountSupersededUseCase
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Provider
import kotlin.coroutines.cancellation.CancellationException

data class SupersededUiState(
    /** The "erase Nyx from this phone?" question is showing. */
    val confirming: Boolean = false,
    val isErasing: Boolean = false,
    val eraseFailed: Boolean = false,
)

/**
 * The blocking screen of a phone whose account moved to another one (WebSocket close 4001). It has
 * one action, erasing Nyx from this phone, after a confirmation. [RetireDeviceUseCase] comes through a [Provider]: it
 * reaches the database and Navia, which nothing may build before the PIN opens the key gate.
 */
@HiltViewModel
class SupersededViewModel @Inject constructor(
    observeSuperseded: ObserveAccountSupersededUseCase,
    private val retireDevice: Provider<RetireDeviceUseCase>,
) : ViewModel() {
    val isSuperseded: StateFlow<Boolean> = observeSuperseded()

    private val _uiState = MutableStateFlow(SupersededUiState())
    val uiState: StateFlow<SupersededUiState> = _uiState.asStateFlow()

    /** The button: asks first, since an erase cannot be undone. */
    fun onEraseClicked() {
        if (_uiState.value.isErasing) return
        _uiState.value = SupersededUiState(confirming = true)
    }

    fun onEraseDismissed() {
        if (!_uiState.value.isErasing) _uiState.value = SupersededUiState()
    }

    /** The user confirmed. The use case restarts the app itself once the phone is erased. */
    fun onEraseConfirmed() {
        if (_uiState.value.isErasing) return
        _uiState.value = SupersededUiState(isErasing = true)
        viewModelScope.launch {
            try {
                retireDevice.get()()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "Erase failed: ${e.javaClass.simpleName}")
                _uiState.value = SupersededUiState(eraseFailed = true)
            }
        }
    }

    private companion object {
        const val TAG = "SupersededVM"
    }
}

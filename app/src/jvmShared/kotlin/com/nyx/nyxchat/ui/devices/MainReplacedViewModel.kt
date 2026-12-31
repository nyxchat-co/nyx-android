package com.nyx.nyxchat.ui.devices

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.domain.devices.DeviceLeaver
import com.nyx.nyxchat.domain.devices.MainReplacedGuard
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Provider
import kotlin.coroutines.cancellation.CancellationException

data class MainReplacedUiState(
    /** The "unlink this device?" question is showing. */
    val confirmingUnlink: Boolean = false,
    val isLeaving: Boolean = false,
)

/**
 * The blocking prompt of a linked device whose main device showed another identity key on the link pair. The user either
 * confirms that the change was theirs, which opens the link pair again, or unlinks this device. [DeviceLeaver] comes through a
 * [Provider]: it reaches the database and Navia, which nothing may build before the PIN opens the key gate.
 */
@HiltViewModel
class MainReplacedViewModel @Inject constructor(
    private val guard: MainReplacedGuard,
    private val leaver: Provider<DeviceLeaver>,
) : ViewModel() {

    val isReplaced: StateFlow<Boolean> = guard.isReplaced

    private val _uiState = MutableStateFlow(MainReplacedUiState())
    val uiState: StateFlow<MainReplacedUiState> = _uiState.asStateFlow()

    fun onConfirmClicked() {
        if (!_uiState.value.isLeaving) guard.confirm()
    }

    fun onUnlinkClicked() {
        if (!_uiState.value.isLeaving) _uiState.value = MainReplacedUiState(confirmingUnlink = true)
    }

    fun onUnlinkDismissed() {
        if (!_uiState.value.isLeaving) _uiState.value = MainReplacedUiState()
    }

    /** The device wipes and closes its own accounts; the app restarts itself once it is done. */
    fun onUnlinkConfirmed() {
        if (_uiState.value.isLeaving) return
        _uiState.value = MainReplacedUiState(isLeaving = true)
        viewModelScope.launch {
            try {
                leaver.get().leave(notice = null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "Leaving the account failed: ${e.javaClass.simpleName}")
                _uiState.value = MainReplacedUiState()
            }
        }
    }

    private companion object {
        const val TAG = "MainReplacedVM"
    }
}

package com.nyx.nyxchat.ui.presence

import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.security.PresenceCheck
import com.nyx.nyxchat.domain.security.PresenceInterval
import com.nyx.nyxchat.ui.base.BaseViewModel
import com.nyx.nyxchat.ui.security.PinStepUp
import com.nyx.nyxchat.ui.security.PinStepUpPrompt
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import javax.inject.Inject

/**
 * What the presence check screen shows. [deadlineWallMs] is when the check erases if nothing
 * unlocks Nyx before, null while it is off; it is shown on this screen only.
 */
data class PresenceUiState(
    val enabled: Boolean = false,
    val interval: PresenceInterval = PresenceInterval.DEFAULT,
    val deadlineWallMs: Long? = null,
    val showEnableDialog: Boolean = false,
)

/**
 * Drives Settings -> Security -> Presence check. Turning the check on and turning it off each go through the PIN step-up first ([stepUp]); the PIN typed there is the
 * unlock that restarts the countdown, and a duress PIN typed there erases, as at every PIN prompt.
 */
@HiltViewModel
class PresenceCheckViewModel
@Inject
constructor(
    private val presenceCheck: PresenceCheck,
    pinStepUp: PinStepUp,
) : BaseViewModel() {
    val stepUp: PinStepUpPrompt = pinStepUp.prompt(viewModelScope)

    private val _uiState = MutableStateFlow(PresenceUiState())
    val uiState: StateFlow<PresenceUiState> = _uiState.asStateFlow()

    init {
        refresh()
    }

    /** Reads the check as it stands, for the deadline moves with every unlock. */
    fun refresh() {
        val status = presenceCheck.status()
        _uiState.update {
            it.copy(
                enabled = status != null,
                interval = status?.interval ?: it.interval,
                deadlineWallMs = status?.deadlineWallMs,
            )
        }
    }

    /** The switch: on opens the interval sheet first, off goes straight to the PIN. */
    fun onToggle(on: Boolean) {
        if (on) {
            _uiState.update { it.copy(showEnableDialog = true) }
        } else {
            stepUp.require { apply(enabled = false, interval = _uiState.value.interval) }
        }
    }

    fun onEnableConfirmed() {
        _uiState.update { it.copy(showEnableDialog = false) }
        stepUp.require { apply(enabled = true, interval = _uiState.value.interval) }
    }

    fun onEnableDismissed() {
        _uiState.update { it.copy(showEnableDialog = false) }
    }

    fun onIntervalPicked(interval: PresenceInterval) {
        _uiState.update { it.copy(interval = interval) }
    }

    private fun apply(enabled: Boolean, interval: PresenceInterval) {
        if (presenceCheck.configure(enabled, interval)) {
            _uiState.update { it.copy(interval = interval) }
        } else {
            showBanner(AppError.ActionFailed(message = "Presence check not saved", messageResId = R.string.presence_save_failed))
        }
        refresh()
    }
}

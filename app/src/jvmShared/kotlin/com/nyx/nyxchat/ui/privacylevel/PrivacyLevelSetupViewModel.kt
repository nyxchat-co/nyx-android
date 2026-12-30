package com.nyx.nyxchat.ui.privacylevel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.backup.RestoreFlowStore
import com.nyx.nyxchat.domain.backup.RestoreMode
import com.nyx.nyxchat.domain.push.model.GooglePush
import com.nyx.nyxchat.domain.push.usecase.GetBackgroundDeliverySettingUseCase
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.tor.usecase.ChooseInitialPrivacyLevelUseCase
import com.nyx.nyxchat.domain.tor.usecase.PrivacyLevelResult
import com.nyx.nyxchat.domain.tor.usecase.SetPrivacyLevelUseCase
import com.nyx.nyxchat.ui.Destinations
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * What the privacy level step shows. Nothing is preselected: [selected] is null until the person taps
 * a level, and Continue stays off until then. [levels] is Standard alone in a build with no onion address.
 */
data class PrivacyLevelSetupUiState(
    val levels: List<PrivacyLevel> = PrivacyLevel.entries,
    val selected: PrivacyLevel? = null,
    val isSaving: Boolean = false,
    /** The last attempt to store the choice failed, and the step stays. */
    val failed: Boolean = false,
    /** The choice is stored: the screen moves on. */
    val done: Boolean = false,
    /** Maximum was entered and the system may freeze the app: the screen sends the person to the app's settings once. */
    val batteryPromptPending: Boolean = false,
    /** What Google's push can do here; until that is known the descriptions make no claim about Google. */
    val googlePush: GooglePush? = null,
) {
    val canContinue: Boolean get() = selected != null && !isSaving
}

/** Onboarding, after the PIN: the first choice of a privacy level. */
@HiltViewModel
class PrivacyLevelSetupViewModel @Inject constructor(
    private val chooseInitialLevel: ChooseInitialPrivacyLevelUseCase,
    private val getBackgroundDelivery: GetBackgroundDeliverySettingUseCase,
    private val flow: RestoreFlowStore,
    private val setLevel: SetPrivacyLevelUseCase,
    private val authState: AuthenticationStateManager,
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        PrivacyLevelSetupUiState(levels = if (chooseInitialLevel.offersTor) PrivacyLevel.entries else listOf(PrivacyLevel.STANDARD)),
    )
    val uiState: StateFlow<PrivacyLevelSetupUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            runCatching { getBackgroundDelivery().googlePush }.onSuccess { push -> _uiState.update { it.copy(googlePush = push) } }
        }
    }

    /** Where the step leads on: a device joining an account goes to its code, anyone else on to the appearance step. */
    val nextRoute: String
        get() = if (flow.mode.value == RestoreMode.LinkDevice) Destinations.LINK_JOIN else Destinations.APPEARANCE_SETUP

    /** Whether the step was entered again, to change the level a link was refused for: the steps between it and the code are done. */
    val isReturn: Boolean get() = authState.isAuthenticated.value

    fun onLevelSelected(level: PrivacyLevel) {
        if (_uiState.value.isSaving) return
        _uiState.update { it.copy(selected = level, failed = false) }
    }

    /** Stores the tapped level. */
    fun onContinueClicked() {
        val level = _uiState.value.selected ?: return
        if (_uiState.value.isSaving) return
        _uiState.update { it.copy(isSaving = true, failed = false) }
        viewModelScope.launch {
            val stored = store(level)
            val promptBattery = stored && level.maxAnonymity && runCatching { getBackgroundDelivery().batteryRestricted }.getOrDefault(false)
            _uiState.update { it.copy(isSaving = false, failed = !stored, done = stored, batteryPromptPending = promptBattery) }
        }
    }

    /**
     * A device whose link was refused for its level comes back here with its session open and a connection made: that is a change,
     * which moves the connection too, and not a first choice.
     */
    private suspend fun store(level: PrivacyLevel): Boolean =
        if (isReturn) setLevel(level) == PrivacyLevelResult.APPLIED else chooseInitialLevel(level)

    /** The screen sent the person to the app's settings. */
    fun onBatteryPromptShown() {
        _uiState.update { it.copy(batteryPromptPending = false) }
    }
}

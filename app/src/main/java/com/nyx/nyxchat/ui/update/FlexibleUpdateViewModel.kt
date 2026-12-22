package com.nyx.nyxchat.ui.update

import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.domain.version.model.FlexibleUpdate
import com.nyx.nyxchat.domain.version.model.UpdateChannel
import com.nyx.nyxchat.domain.version.model.UpdateLevel
import com.nyx.nyxchat.domain.version.model.listedVersionCode
import com.nyx.nyxchat.domain.version.usecase.CheckFlexibleUpdateUseCase
import com.nyx.nyxchat.domain.version.usecase.CompleteFlexibleUpdateUseCase
import com.nyx.nyxchat.domain.version.usecase.DismissUpdateVersionUseCase
import com.nyx.nyxchat.domain.version.usecase.GetDismissedUpdateVersionUseCase
import com.nyx.nyxchat.domain.version.usecase.GetUpdateChannelUseCase
import com.nyx.nyxchat.domain.version.usecase.ObserveFlexibleUpdateUseCase
import com.nyx.nyxchat.domain.version.usecase.StartFlexibleUpdateUseCase
import com.nyx.nyxchat.domain.websocket.usecase.ObserveSoftUpdateUseCase
import com.nyx.nyxchat.domain.websocket.usecase.ObserveUpdateRequiredUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * The update banner of the chat list, for a newer build the mediator announces while it still
 * takes this one. [banner] is [FlexibleUpdate.None] (nothing shows) while the mediator refuses
 * this build, since the required update, [UpdateRequiredViewModel], wins; while the mediator
 * announces nothing; and, for an available update, while the user dismissed this version or a
 * newer one, so the same version does not nag again and only a newer one shows it again. An urgent
 * update ([urgent]) cannot be dismissed, and shows on every start of the app.
 *
 * Created with the chat list only: asking Play contacts Google, and the list is not a call or a
 * whistle report's composer.
 */
@HiltViewModel
class FlexibleUpdateViewModel @Inject constructor(
    observeUpdateRequiredUseCase: ObserveUpdateRequiredUseCase,
    observeFlexibleUpdateUseCase: ObserveFlexibleUpdateUseCase,
    observeSoftUpdateUseCase: ObserveSoftUpdateUseCase,
    getUpdateChannelUseCase: GetUpdateChannelUseCase,
    getDismissedUpdateVersionUseCase: GetDismissedUpdateVersionUseCase,
    private val checkFlexibleUpdateUseCase: CheckFlexibleUpdateUseCase,
    private val startFlexibleUpdateUseCase: StartFlexibleUpdateUseCase,
    private val completeFlexibleUpdateUseCase: CompleteFlexibleUpdateUseCase,
    private val dismissUpdateVersionUseCase: DismissUpdateVersionUseCase,
) : ViewModel() {

    private val updateRequired = observeUpdateRequiredUseCase()
    private val softUpdate = observeSoftUpdateUseCase()
    private val dismissedVersionCode = MutableStateFlow(getDismissedUpdateVersionUseCase())

    /** Where this install came from, which decides where its update comes from. */
    val channel: UpdateChannel = getUpdateChannelUseCase()

    /** Whether the update is a security update: the banner speaks in the error tone and has no close. */
    val urgent: StateFlow<Boolean> = combine(softUpdate, updateRequired) { soft, required ->
        required == null && soft?.level == UpdateLevel.URGENT
    }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val banner: StateFlow<FlexibleUpdate> = combine(
        observeFlexibleUpdateUseCase(),
        updateRequired,
        dismissedVersionCode,
        softUpdate,
    ) { update, required, dismissed, soft ->
        val code = update.listedVersionCode
        val dismissedByUser = soft?.level != UpdateLevel.URGENT && code != null && code <= dismissed
        if (required != null || code == null || dismissedByUser) FlexibleUpdate.None else update
    }.stateIn(viewModelScope, SharingStarted.Eagerly, FlexibleUpdate.None)

    init {
        // A newer announcement from a later session changes what the banner offers, and so does the
        // required update lifting: the session that lifts it may announce before the gate clears
        viewModelScope.launch {
            combine(softUpdate, updateRequired) { soft, required -> soft to (required == null) }
                .distinctUntilChanged()
                .drop(1)
                .collect { (_, notRequired) -> if (notRequired) refresh() }
        }
    }

    /** Sets the banner from what the mediator announced; the list calls it when it comes on screen. */
    fun refresh() {
        // The required update asks Play for the immediate flow itself
        if (updateRequired.value != null) return
        viewModelScope.launch { checkFlexibleUpdateUseCase(softUpdate.value) }
    }

    /**
     * The banner's Update: on Play, Play asks for consent through [launcher], then downloads in the
     * background; on any other channel, or where Play offers none, [openUpdate] opens the link.
     */
    fun onUpdateTapped(launcher: ActivityResultLauncher<IntentSenderRequest>, openUpdate: () -> Unit) {
        if (banner.value !is FlexibleUpdate.Available) return
        viewModelScope.launch {
            if (channel != UpdateChannel.Play || !startFlexibleUpdateUseCase(launcher)) openUpdate()
        }
    }

    /** The banner's Restart to update: installs the downloaded build, and Play restarts the app. */
    fun onRestartTapped() {
        if (banner.value !is FlexibleUpdate.Downloaded) return
        viewModelScope.launch { completeFlexibleUpdateUseCase() }
    }

    /** The banner's close: this version, and every older one, stays hidden. An urgent update has no close. */
    fun onDismissed() {
        if (urgent.value) return
        val code = banner.value.listedVersionCode ?: return
        dismissUpdateVersionUseCase(code)
        dismissedVersionCode.value = code
    }
}

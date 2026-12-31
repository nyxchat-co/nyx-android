package com.nyx.nyxchat.ui.welcome

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.di.IoDispatcher
import com.nyx.nyxchat.domain.backup.RestoreFlowStore
import com.nyx.nyxchat.domain.backup.RestoreMode
import com.nyx.nyxchat.domain.backup.RestoreNotice
import com.nyx.nyxchat.domain.devices.PlatformCapabilities
import com.nyx.nyxchat.domain.onboarding.model.StartDestination
import com.nyx.nyxchat.domain.onboarding.usecase.GetStartDestinationUseCase
import com.nyx.nyxchat.domain.transfer.ErasedNoticeStore
import com.nyx.nyxchat.domain.transfer.WipeNotice
import com.nyx.nyxchat.ui.Destinations
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException

data class WelcomeRestoreUiState(
    /** The choice between a transfer and a backup file is showing. */
    val showChoice: Boolean = false,
)

/**
 * The "Restore or transfer from old phone" part of Welcome: the choice, the memory of it through PIN
 * setup ([RestoreFlowStore]) and the notice a failed restore leaves behind.
 */
@HiltViewModel
class WelcomeRestoreViewModel @Inject constructor(
    private val getStartDestination: GetStartDestinationUseCase,
    private val flow: RestoreFlowStore,
    private val erasedNotice: ErasedNoticeStore,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    capabilities: PlatformCapabilities,
) : ViewModel() {
    /** Welcome offers only to join an existing account: this platform makes none. */
    val linkOnly: Boolean = !capabilities.canCreateAccount

    init {
        // The restart after "transfer to a new phone" or "erase Nyx from this phone" lands here.
        viewModelScope.launch {
            when (withContext(ioDispatcher) { erasedNotice.consume() }) {
                WipeNotice.PhoneErased -> flow.fail(RestoreNotice.PhoneErased)
                WipeNotice.LinkUnfinished -> flow.fail(RestoreNotice.LinkUnfinished)
                WipeNotice.LinkNoSpace -> flow.fail(RestoreNotice.LinkNoSpace)
                null -> Unit
            }
        }
    }

    private val _uiState = MutableStateFlow(WelcomeRestoreUiState())
    val uiState: StateFlow<WelcomeRestoreUiState> = _uiState.asStateFlow()

    /** Why the last restore failed, until dismissed. */
    val notice: StateFlow<RestoreNotice?> = flow.notice

    private val _destinations = Channel<String>(Channel.BUFFERED)
    val destinations: Flow<String> = _destinations.receiveAsFlow()

    fun onRestoreOrTransferClicked() {
        _uiState.value = WelcomeRestoreUiState(showChoice = true)
    }

    fun onChoiceDismissed() {
        _uiState.value = WelcomeRestoreUiState(showChoice = false)
    }

    /** The user picked [mode]: remember it, then go through the normal PIN setup first. */
    fun onModeChosen(mode: RestoreMode) {
        _uiState.value = WelcomeRestoreUiState(showChoice = false)
        viewModelScope.launch {
            val destination = try {
                when (getStartDestination().destination) {
                    // Onboarding already finished here: there is nothing to restore onto.
                    StartDestination.LOGIN -> Destinations.LOGIN
                    StartDestination.WELCOME -> Destinations.PIN_CODE_SET_UP
                    StartDestination.CLEAR_APP_DATA -> Destinations.CLEAR_APP_DATA
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Destinations.PIN_CODE_SET_UP
            }
            if (destination == Destinations.PIN_CODE_SET_UP) flow.choose(mode)
            _destinations.trySend(destination)
        }
    }

    fun onNoticeDismissed() {
        flow.dismissNotice()
    }
}

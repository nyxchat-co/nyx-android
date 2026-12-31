package com.nyx.nyxchat.ui.toroffer

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.tor.model.StandardOffer
import com.nyx.nyxchat.domain.tor.usecase.ObserveStandardOfferUseCase
import com.nyx.nyxchat.domain.tor.usecase.SwitchToStandardUseCase
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.inapp.InAppNotifier
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** The offer of Standard and what its buttons do. Nothing here switches without a tap. */
@HiltViewModel
class StandardOfferViewModel @Inject constructor(
    private val observeStandardOffer: ObserveStandardOfferUseCase,
    private val switchToStandard: SwitchToStandardUseCase,
    private val navigationHandler: NavigationHandler,
    private val notifier: InAppNotifier,
    @ApplicationScope private val appScope: CoroutineScope,
) : ViewModel() {

    private val switching = MutableStateFlow(false)

    /** Null while there is nothing to offer, and while a switch runs. */
    val offer: StateFlow<StandardOffer?> = combine(observeStandardOffer(), switching) { offer, busy -> offer.takeUnless { busy } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_AFTER_MS, replayExpirationMillis = 0), null)

    fun onKeepWaiting() = observeStandardOffer.keepWaiting()

    /** The settings stand where the sheet was, so it waits like "Keep waiting". */
    fun onOpenSettings() {
        observeStandardOffer.keepWaiting()
        navigationHandler.navigate(Destinations.TOR_SETTINGS) { launchSingleTop = true }
    }

    /** The change runs in the application scope, so leaving the screen does not cut it short. */
    fun onSwitchToStandard() {
        if (!switching.compareAndSet(expect = false, update = true)) return
        appScope.launch {
            try {
                notifier.reportingLevelChange { switchToStandard() }
            } finally {
                switching.value = false
            }
        }
    }

    private companion object {
        const val STOP_AFTER_MS = 5_000L
    }
}

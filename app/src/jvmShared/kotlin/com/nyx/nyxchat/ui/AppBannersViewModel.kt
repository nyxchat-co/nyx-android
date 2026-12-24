package com.nyx.nyxchat.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.model.ConnectionIndicator
import com.nyx.nyxchat.domain.network.usecase.ObserveConnectionIndicatorUseCase
import com.nyx.nyxchat.domain.security.PresenceCheck
import com.nyx.nyxchat.ui.inapp.InAppNotifier
import com.nyx.nyxchat.ui.inapp.NoticeAction
import com.nyx.nyxchat.ui.inapp.NoticeText
import com.nyx.nyxchat.ui.inapp.NoticeTone
import com.nyx.nyxchat.ui.inapp.NyxNotice
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * What the app says at its top whatever screen is open: the connection strip, and the notices of a
 * Navia that could not open and of an unlock that was not counted. The device integrity warning
 * stays with [AppViewModel], which only the phone has.
 */
@HiltViewModel
class AppBannersViewModel
@Inject
constructor(
    private val notifier: InAppNotifier,
    observeConnectionIndicatorUseCase: ObserveConnectionIndicatorUseCase,
    private val authStateManager: AuthenticationStateManager,
    private val navigationHandler: NavigationHandler,
    private val presenceCheck: PresenceCheck,
) : ViewModel() {
    /**
     * The connection strip's wording; the socket decides it, and a short outage never shows. The
     * last reading is not kept once the screen stops listening: the one that comes back starts
     * hidden, as the flow does, instead of showing a stale strip that then hides and shows again.
     */
    val connectionIndicator: StateFlow<ConnectionIndicator> = observeConnectionIndicatorUseCase()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STATE_SHARING_TIMEOUT_MS, replayExpirationMillis = 0), ConnectionIndicator.HIDDEN)

    /** Opens the Tor settings from the connection strip, which sits outside the navigation host. */
    fun openTorSettings() {
        navigationHandler.navigate(Destinations.TOR_SETTINGS) { launchSingleTop = true }
    }

    private val _sessionFailure = MutableStateFlow<NyxNotice?>(null)

    /** A PIN that unlocked but could not open Navia leaves a session that does nothing: the notice stays, with a retry, until Navia opens or the app locks. */
    val sessionFailure: StateFlow<NyxNotice?> = _sessionFailure.asStateFlow()

    init {
        collectNaviaInitFailure()
        collectUnlockNotCounted()
    }

    /** An unlock the presence check could not write down: the notice says the deadline did not move. */
    private fun collectUnlockNotCounted() {
        viewModelScope.launch {
            presenceCheck.unlockNotCounted.collect { notifier.error(R.string.presence_unlock_not_counted) }
        }
    }

    private fun collectNaviaInitFailure() {
        viewModelScope.launch {
            authStateManager.naviaInitFailed.collect { failed -> _sessionFailure.value = if (failed) naviaFailure() else null }
        }
    }

    private fun naviaFailure() = NyxNotice(
        NoticeTone.Error,
        NoticeText(R.string.error_session_start_failed),
        action = NoticeAction(R.string.error_action_retry) {
            _sessionFailure.value = null
            authStateManager.retryNaviaInitialization()
        },
    )

    private companion object {
        const val STATE_SHARING_TIMEOUT_MS = 5_000L
    }
}

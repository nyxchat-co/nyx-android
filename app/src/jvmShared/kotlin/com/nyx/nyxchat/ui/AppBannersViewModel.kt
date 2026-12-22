package com.nyx.nyxchat.ui

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.ConnectionIndicator
import com.nyx.nyxchat.domain.network.usecase.ObserveConnectionIndicatorUseCase
import com.nyx.nyxchat.domain.security.PresenceCheck
import com.nyx.nyxchat.ui.error.BannerMessage
import com.nyx.nyxchat.ui.error.ErrorHandler
import com.nyx.nyxchat.ui.error.QrErrorProvider
import com.nyx.nyxchat.ui.error.toBannerMessage
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * What a banner offers besides its text: [label] is the button's text, or null for the standard
 * "Retry"; [onClick] runs when it is tapped.
 */
@Immutable
data class BannerAction(val label: String?, val onClick: () -> Unit)

/**
 * The banner at the top of the app: errors raised anywhere, a Navia that could not open, and the
 * connection strip. The device integrity warning stays with [AppViewModel], which only the phone has.
 */
@HiltViewModel
class AppBannersViewModel
@Inject
constructor(
    val errorHandler: ErrorHandler,
    private val qrErrorProvider: QrErrorProvider,
    observeConnectionIndicatorUseCase: ObserveConnectionIndicatorUseCase,
    private val authStateManager: AuthenticationStateManager,
    private val navigationHandler: NavigationHandler,
    private val presenceCheck: PresenceCheck,
) : ViewModel() {
    private val _errorMessage = MutableStateFlow<BannerMessage?>(null)
    val errorMessage: StateFlow<BannerMessage?> = _errorMessage.asStateFlow()

    private val _errorAction = MutableStateFlow<BannerAction?>(null)

    /** The action the banner on screen offers, such as a retry; null for a banner that only tells. */
    val errorAction: StateFlow<BannerAction?> = _errorAction.asStateFlow()

    /** The wait that closes the banner on screen; a newer banner replaces it. */
    private var dismissJob: Job? = null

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

    init {
        collectQrErrors()
        collectErrorEvents()
        collectNaviaInitFailure()
        collectUnlockNotCounted()
    }

    /**
     * Shows an error message in the banner that auto-dismisses after 3 seconds, or after
     * [ACTION_BANNER_MS] when it offers an [action] the person has to have time to reach. A
     * [persistent] banner stays until [dismissErrorMessage].
     */
    fun showErrorMessage(message: BannerMessage, action: BannerAction? = null, persistent: Boolean = false) {
        dismissJob?.cancel()
        _errorMessage.value = message
        _errorAction.value = action
        if (persistent) return

        dismissJob = viewModelScope.launch {
            kotlinx.coroutines.delay(if (action == null) BANNER_MS else ACTION_BANNER_MS)
            clearBanner()
            // A session that could not open is still unusable once another banner has come and gone
            if (authStateManager.naviaInitFailed.value) showNaviaFailure()
        }
    }

    /**
     * Manually dismisses the error message
     */
    fun dismissErrorMessage() {
        dismissJob?.cancel()
        clearBanner()
    }

    /** The banner's action was tapped: it runs, and the banner goes. */
    fun onErrorActionClicked() {
        val action = _errorAction.value ?: return
        dismissErrorMessage()
        action.onClick()
    }

    private fun clearBanner() {
        _errorMessage.value = null
        _errorAction.value = null
    }

    private fun collectQrErrors() {
        viewModelScope.launch {
            qrErrorProvider.qrErrors.collect { errorMessage ->
                showErrorMessage(errorMessage)
            }
        }
    }

    /**
     * Collects error events from ErrorHandler and routes them to the banner system
     * instead of showing snackbars at the bottom.
     */
    private fun collectErrorEvents() {
        viewModelScope.launch {
            errorHandler.errorEvents.collect { errorEvent ->
                // The banner resolves the localized copy in the Composable
                val action = errorEvent.action?.let { BannerAction(label = errorEvent.actionLabel, onClick = it) }
                showErrorMessage(errorEvent.error.toBannerMessage(), action)
            }
        }
    }

    /** An unlock the presence check could not write down: the banner says the deadline did not move. */
    private fun collectUnlockNotCounted() {
        viewModelScope.launch {
            presenceCheck.unlockNotCounted.collect {
                errorHandler.handleError(AppError.ActionFailed(message = "Unlock not counted", messageResId = R.string.presence_unlock_not_counted))
            }
        }
    }

    /**
     * A PIN that unlocked but could not open Navia leaves a session that does nothing. The banner
     * says so and stays, with a retry, until Navia opens or the app locks.
     */
    private fun collectNaviaInitFailure() {
        viewModelScope.launch {
            authStateManager.naviaInitFailed.collect { failed ->
                if (failed) {
                    showNaviaFailure()
                } else if (_errorMessage.value == naviaBanner) {
                    dismissErrorMessage()
                }
            }
        }
    }

    private fun showNaviaFailure() {
        showErrorMessage(
            naviaBanner,
            action = BannerAction(label = null, onClick = authStateManager::retryNaviaInitialization),
            persistent = true,
        )
    }

    private companion object {
        const val BANNER_MS = 3_000L
        const val ACTION_BANNER_MS = 8_000L
        private const val STATE_SHARING_TIMEOUT_MS = 5_000L
        val naviaBanner = BannerMessage.Resource(R.string.error_session_start_failed)
    }
}

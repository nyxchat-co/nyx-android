package com.nyx.nyxchat.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.auth.SessionUsableCheck
import com.nyx.nyxchat.domain.auth.usableOrFalse
import com.nyx.nyxchat.domain.onboarding.model.StartDestination
import com.nyx.nyxchat.domain.onboarding.usecase.GetStartDestinationUseCase
import com.nyx.nyxchat.domain.pay.PaywallRequests
import com.nyx.nyxchat.domain.security.PresenceCheck
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Picks the route the app opens on and publishes whether onboarding finished on this device.
 *
 * The decision itself belongs to [GetStartDestinationUseCase]; this ViewModel maps its answer to a
 * route and hands the setup flag to [AuthenticationStateManager], which the WebSocket connect and
 * the group-invite list wait on.
 *
 * A set-up install opens on the PIN, except in an activity created anew while this process holds a
 * session that is still usable ([SessionUsableCheck]): BACK from the root screen, which finishes
 * the activity of a task the launcher did not start, or a launch that makes a new task. That
 * activity opens on Home, as the one it replaces would have shown it, so only the lock deadline the
 * user chose in Settings asks for the PIN again. The check locks first when the deadline has
 * passed, so a session past it opens on the PIN. A new process has no open session.
 */
@HiltViewModel
class NavigationViewModel
@Inject
constructor(
    private val getStartDestinationUseCase: GetStartDestinationUseCase,
    private val authStateManager: AuthenticationStateManager,
    private val presenceCheck: PresenceCheck,
    private val sessionUsableCheck: SessionUsableCheck,
    val navigationHandler: NavigationHandler,
    val paywallRequests: PaywallRequests,
) : ViewModel() {
    private val _startDestination = MutableStateFlow<String?>(null)
    val startDestination: StateFlow<String?> = _startDestination.asStateFlow()

    init {
        checkStartDestination()
    }

    /** Whether only a gate may be on screen ([AuthenticationStateManager.isBehindPin]); read at each start of the activity and each navigation. */
    fun isBehindPin(): Boolean = authStateManager.isBehindPin()

    /** [AuthenticationStateManager.isLocked]: while it is true no destination past the PIN is drawn, not even one a recreated activity restores. */
    val isLocked: StateFlow<Boolean> get() = authStateManager.isLocked

    private fun checkStartDestination() {
        // A presence erase is under way: the splash holds until the restart, no route is chosen
        if (presenceCheck.isErasing) return
        viewModelScope.launch {
            // The use case turns every failure into an answer with checkFailed set and rethrows
            // only cancellation, so there is nothing left to catch here.
            val result = getStartDestinationUseCase()
            if (presenceCheck.isErasing) return@launch

            // WebSocketInitializer and GlobalModalManager wait on this flag. A failed check says
            // nothing about this device's setup, so it leaves the flag at its current value, with
            // one exception: LOGIN after a failed check is the answer of a committed key vault
            // whose setup flag was lost. That setup is finished, and the PIN that opens the vault
            // has to start the session with Navia and the socket like any other login.
            if (!result.checkFailed || result.destination == StartDestination.LOGIN) {
                authStateManager.setSetupCompletedState(result.destination == StartDestination.LOGIN)
            }

            _startDestination.value =
                when (result.destination) {
                    StartDestination.LOGIN -> when {
                        !sessionUsableCheck.usableOrFalse() -> Destinations.LOGIN
                        result.joinPending -> Destinations.LINK_JOIN
                        else -> Destinations.HOME
                    }
                    StartDestination.WELCOME -> Destinations.WELCOME
                    StartDestination.CLEAR_APP_DATA -> Destinations.CLEAR_APP_DATA
                }
        }
    }
}

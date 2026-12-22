package com.nyx.nyxchat.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.NavController
import com.nyx.nyxchat.ui.Destinations
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Collects navigation events while the activity is started. Each start runs [applyNavigationEvents]
 * again, so every `onStart` of the activity looks at the lock: [isBehindPin] says whether only a
 * gate may be on screen.
 */
@Composable
fun NavigationEventEffect(
    navigationEvents: Flow<NavigationEvent>,
    navController: NavController,
    isBehindPin: () -> Boolean,
) {
    val lifecycleOwner = LocalLifecycleOwner.current

    LaunchedEffect(navController, lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            navController.applyNavigationEvents(navigationEvents, isBehindPin)
        }
    }
}

/**
 * Applies [events] to this controller once it has a back stack. Until the NavHost has set the
 * graph there is nothing to pop to, and an event taken then (a login queued while no activity
 * existed) would throw; it waits in the channel instead.
 *
 * No screen past the PIN is shown while [isBehindPin] holds, in any activity:
 * - At each start, once this collector is registered, a controller showing anything but a gate
 *   ([GATE_ROUTES]) goes to the login screen. A second activity brought back from the recents after
 *   the lock gave its login screen to another one still holds its old back stack, a chat say. The
 *   check comes after the registration ([NavigationHandlerImpl] registers before it first
 *   suspends), so a lock that the check does not see yet reaches this collector as its event.
 * - While it holds, only an event that goes to a gate is applied. A navigation a screen or
 *   ViewModel queued before the lock (a chat opened once a send finished) would otherwise open
 *   over the login screen.
 */
internal suspend fun NavController.applyNavigationEvents(
    events: Flow<NavigationEvent>,
    isBehindPin: () -> Boolean,
) {
    currentBackStackEntryFlow.first()
    coroutineScope {
        launch(start = CoroutineStart.UNDISPATCHED) {
            events.collect { event -> if (!isBehindPin() || event.opensGate()) handleNavigationEvent(event) }
        }
        if (isBehindPin() && currentDestination?.route !in GATE_ROUTES) {
            handleNavigationEvent(NavigationEvent.NavigateAndClearStack(Destinations.LOGIN))
        }
    }
}

private fun NavigationEvent.opensGate(): Boolean = when (this) {
    is NavigationEvent.NavigateAndClearStack -> route in GATE_ROUTES
    is NavigationEvent.Navigate -> route in GATE_ROUTES
    else -> false
}

/**
 * Extension function to safely navigate with lifecycle awareness
 */
@Composable
fun NavController.ObserveNavigationEvents(
    navigationHandler: NavigationHandler,
    isBehindPin: () -> Boolean,
) {
    NavigationEventEffect(
        navigationEvents = navigationHandler.navigationEvents,
        navController = this,
        isBehindPin = isBehindPin,
    )
}

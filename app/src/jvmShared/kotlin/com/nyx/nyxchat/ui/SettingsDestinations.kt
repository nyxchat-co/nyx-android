package com.nyx.nyxchat.ui

import androidx.compose.runtime.remember
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import com.nyx.nyxchat.ui.duress.DuressPinScreen
import com.nyx.nyxchat.ui.hidden.HiddenCodeScreen
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.navigation.pastPin
import com.nyx.nyxchat.ui.pinsetup.ChangePinScreen
import com.nyx.nyxchat.ui.settings.licences.LicencesScreen
import com.nyx.nyxchat.ui.settings.tor.TorAdvancedScreen
import com.nyx.nyxchat.ui.settings.tor.TorSettingsScreen

/** What Settings opens that a phone and a computer share: the PIN screens, the secret code, the privacy level with its Tor page, and the licences. */
fun NavGraphBuilder.settingsDestinations(navController: NavController, navigationHandler: NavigationHandler) {
    pastPin(Destinations.CHANGE_PIN) {
        ChangePinScreen(navigationHandler = navigationHandler)
    }

    pastPin(Destinations.DURESS_PIN) {
        DuressPinScreen(navigationHandler = navigationHandler)
    }

    pastPin(Destinations.HIDDEN_CODE) {
        HiddenCodeScreen(navigationHandler = navigationHandler)
    }

    pastPin(Destinations.TOR_SETTINGS) {
        TorSettingsScreen(
            navigationHandler = navigationHandler,
            onAdvancedClick = { navigationHandler.navigate(Destinations.TOR_ADVANCED) { launchSingleTop = true } },
        )
    }

    pastPin(Destinations.TOR_ADVANCED) {
        val levelScreen = remember(it) { navController.getBackStackEntry(Destinations.TOR_SETTINGS) }
        TorAdvancedScreen(navigationHandler = navigationHandler, viewModel = hiltViewModel(levelScreen))
    }

    pastPin(Destinations.LICENCES) {
        LicencesScreen(navigationHandler = navigationHandler)
    }
}

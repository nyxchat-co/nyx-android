package com.nyx.nyxchat.ui.window.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.navigation.pastPin
import com.nyx.nyxchat.ui.settings.SettingsScreen
import com.nyx.nyxchat.ui.settings.SettingsUiState
import com.nyx.nyxchat.ui.settings.SettingsViewModel
import com.nyx.nyxchat.ui.settings.licences.LicencesScreen

/**
 * The pages of Settings in the right pane of a window, at the routes the phone's screens of the same things have.
 *
 * @param section gives the entry whose [SettingsViewModel] the list and the pages share, for the entry of a page
 * @param back gives the way back a page offers, or null where the list is beside it
 */
fun NavGraphBuilder.windowSettingsDestinations(
    navigation: NavController,
    navigationHandler: NavigationHandler,
    section: (NavBackStackEntry) -> NavBackStackEntry,
    back: @Composable () -> SettingsBack?,
) {
    @Composable
    fun shared(entry: NavBackStackEntry): SettingsViewModel = hiltViewModel(remember(entry) { section(entry) })

    fun page(topic: SettingsTopic, standsAlone: Boolean = false, content: @Composable (SettingsUiState, SettingsViewModel) -> Unit) {
        pastPin(topic.route) { SettingsHost(navigationHandler, shared(it), standsAlone, content) }
    }

    page(SettingsTopic.PROFILE) { state, viewModel -> ProfilePage(state, viewModel, back()) }
    page(SettingsTopic.SECURITY) { state, viewModel -> SecurityPage(state, viewModel, back()) }
    // The way to Tor stays open when the profile cannot be read
    page(SettingsTopic.PRIVACY, standsAlone = true) { state, viewModel ->
        PrivacyPage(
            state = state,
            viewModel = viewModel,
            tor = hiltViewModel(),
            onAdvanced = { navigationHandler.navigate(Destinations.TOR_ADVANCED) { launchSingleTop = true } },
            back = back(),
        )
    }
    page(SettingsTopic.CHATS) { state, viewModel -> ChatsPage(state, viewModel, back()) }
    page(SettingsTopic.APPEARANCE) { state, viewModel -> AppearancePage(state, viewModel, back()) }
    page(SettingsTopic.ABOUT) { _, viewModel ->
        AboutPage(viewModel, onLicences = { navigationHandler.navigate(Destinations.LICENCES) { launchSingleTop = true } }, back = back())
    }

    pastPin(SettingsTopic.COMPUTER.route) { ComputerPage(hiltViewModel(), hiltViewModel(), back()) }

    pastPin(Destinations.TOR_ADVANCED) {
        val privacy = remember(it) { navigation.getBackStackEntry(Destinations.TOR_SETTINGS) }
        val level = stringResource(SettingsTopic.PRIVACY.titleRes())
        AdvancedPage(hiltViewModel(privacy), SettingsBack(level, navigationHandler::navigateUp))
    }

    pastPin(Destinations.CHANGE_PIN) {
        UnderPanel(shared(it))
        ChangePinPanel(hiltViewModel(), navigationHandler::navigateUp)
    }
    pastPin(Destinations.DURESS_PIN) {
        UnderPanel(shared(it))
        DuressPinPanel(hiltViewModel(), navigationHandler::navigateUp)
    }
    pastPin(Destinations.HIDDEN_CODE) {
        UnderPanel(shared(it))
        SecretCodePanel(hiltViewModel(), navigationHandler::navigateUp)
    }

    pastPin(Destinations.LICENCES) { LicencesScreen(navigationHandler = navigationHandler) }
}

/** The page beside the list while no other is open: our profile. */
@Composable
fun SettingsFrontPage(navigationHandler: NavigationHandler, viewModel: SettingsViewModel = hiltViewModel()) {
    // The model goes on in the other pages: a name that is being edited here must not open over them
    DisposableEffect(viewModel) { onDispose(viewModel::onDisplayNameEditCancelled) }
    SettingsHost(navigationHandler, viewModel) { state, model -> ProfilePage(state, model, back = null) }
}

/** A page with everything the phone's settings screen does around its list: the step-up, the panels and what a choice opens. */
@Composable
private fun SettingsHost(
    navigationHandler: NavigationHandler,
    viewModel: SettingsViewModel,
    standsAlone: Boolean = false,
    content: @Composable (SettingsUiState, SettingsViewModel) -> Unit,
) {
    SettingsScreen(navigationHandler = navigationHandler, viewModel = viewModel, page = { state -> content(state, viewModel) }, pageStandsAlone = standsAlone)
}

/** The page a PIN panel stands over. Drawn alone, as the panel covers it and the screen it came from reads the events. */
@Composable
private fun UnderPanel(viewModel: SettingsViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    SecurityPage(state, viewModel, back = null)
}

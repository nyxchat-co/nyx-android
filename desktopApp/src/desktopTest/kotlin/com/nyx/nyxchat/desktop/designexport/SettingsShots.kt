@file:OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)

package com.nyx.nyxchat.desktop.designexport

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.rememberNavController
import com.nyx.nyxchat.desktop.di.DesktopComponent
import com.nyx.nyxchat.desktop.shell.MainWindow
import com.nyx.nyxchat.desktop.shell.openSettings
import com.nyx.nyxchat.desktop.shell.openSettingsPage
import com.nyx.nyxchat.domain.model.ThemeMode
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.navigation.NavigationHandlerImpl
import com.nyx.nyxchat.ui.window.WindowModals
import kotlinx.coroutines.flow.first

private const val SOURCE = "com.nyx.nyxchat.ui.window.settings"
private val DIGITS = listOf(Key.One, Key.Two, Key.Three, Key.Four, Key.Five, Key.Six)

/** The window with the Settings section open, on [pages] opened one over another. */
@Composable
private fun SettingsStage(component: DesktopComponent, mode: ThemeMode, pages: List<String>) {
    Stage(component, mode) {
        WindowModals {
            val navigation = remember { NavigationHandlerImpl() }
            val pane = rememberNavController()
            MainWindow(navigation, component.shellCommands, component.observeUnreadCount(), pane, topInset = 40.dp)
            LaunchedEffect(Unit) {
                pane.currentBackStackEntryFlow.first()
                pane.openSettings()
                pages.forEachIndexed { index, page -> if (index == 0) pane.openSettingsPage(page) else pane.navigate(page) }
            }
        }
    }
}

private fun SkikoComposeUiTest.typePin() {
    onNodeWithContentDescription("digits entered", substring = true).performKeyInput { DIGITS.forEach { pressKey(it) } }
    // The PIN is checked off the UI thread
    settle(12)
}

private class Page(val state: String, val description: String, val pages: List<String> = emptyList(), val act: SkikoComposeUiTest.() -> Unit = {})

/** Every page of the Settings section, its panels, and the two states of a narrow window. */
internal fun settingsShots(component: DesktopComponent) {
    val shots = listOf(
        Page("profile", "Settings as it opens: the profile beside the list."),
        Page("name", "The name and picture panel.") { onNodeWithContentDescription("Edit display name").performClick() },
        Page("security", "The PINs, the lock time and the secret code.", listOf("settings/security")),
        Page("lock-menu", "The lock times.", listOf("settings/security")) { onNodeWithContentDescription("Lock after").performClick() },
        Page("change-pin", "Changing the PIN.", listOf("settings/security", Destinations.CHANGE_PIN)),
        Page("duress-ask", "The PIN asked again before the duress PIN.", listOf("settings/security", Destinations.DURESS_PIN)),
        Page("duress", "Setting the duress PIN.", listOf("settings/security", Destinations.DURESS_PIN)) { typePin() },
        Page("secret-code", "Setting the secret code.", listOf("settings/security", Destinations.HIDDEN_CODE)) { typePin() },
        Page("privacy", "The privacy level and what leaves the computer.", listOf(Destinations.TOR_SETTINGS)),
        Page("tor-advanced", "Bridge lines and resetting Tor.", listOf(Destinations.TOR_SETTINGS, Destinations.TOR_ADVANCED)),
        Page("chats", "Text size, media quality and double click.", listOf("settings/chats")),
        Page("appearance", "Theme and language.", listOf("settings/appearance")),
        Page("computer", "History and unlinking.", listOf(Destinations.LINKED_DEVICES)),
        Page("unlink", "The question before unlinking.", listOf(Destinations.LINKED_DEVICES)) {
            onNodeWithText("Unlink this computer").performClick()
            settle()
            typePin()
        },
        Page("about", "Version, terms and licences.", listOf("settings/about")),
        Page("licences", "The third-party notices.", listOf("settings/about", Destinations.LICENCES)),
    )
    for (page in shots) {
        capture(Shot("settings", "section", page.state, SOURCE, page.description), act = page.act) { mode -> SettingsStage(component, mode, page.pages) }
    }
    capture(Shot("settings", "section", "narrow-list", SOURCE, "A narrow window on the list of Settings."), widthDp = 480) { mode ->
        SettingsStage(component, mode, emptyList())
    }
    capture(Shot("settings", "section", "narrow-page", SOURCE, "A page that fills a narrow window."), widthDp = 480) { mode ->
        SettingsStage(component, mode, listOf("settings/security"))
    }
}

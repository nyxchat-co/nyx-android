package com.nyx.nyxchat.desktop.designexport

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.desktop.SETTINGS_PANE
import com.nyx.nyxchat.desktop.di.DesktopComponent
import com.nyx.nyxchat.domain.devices.JoinStep
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.common.QrBitmap
import com.nyx.nyxchat.ui.components.BadgeCount
import com.nyx.nyxchat.ui.components.ErrorBanner
import com.nyx.nyxchat.ui.components.FilterChip
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.GlassTextField
import com.nyx.nyxchat.ui.login.LogInScreen
import com.nyx.nyxchat.ui.navigation.NavigationHandlerImpl
import com.nyx.nyxchat.ui.pinsetup.PinSetupContent
import com.nyx.nyxchat.ui.platform.ChatListSearch
import com.nyx.nyxchat.ui.privacylevel.PrivacyLevelSetupScreen
import com.nyx.nyxchat.ui.settings.SettingsScreen
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.transfer.LinkJoinScreen
import com.nyx.nyxchat.ui.transfer.LinkJoinUiState
import com.nyx.nyxchat.ui.transfer.LinkJoinViewModel
import com.nyx.nyxchat.ui.welcome.WelcomeScreen
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.AfterClass
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Test

/**
 * Renders every screen of the desktop app into PNGs for a designer: `./gradlew :desktopApp:designExport`. It runs only through that
 * task (the property below is what switches it on), so the normal test run skips it.
 */
@OptIn(ExperimentalTestApi::class)
class DesignExportTest {
    @Test
    fun onboarding() {
        val component = fresh.component
        val nav = NavigationHandlerImpl()
        capture(Shot("onboarding", "welcome", "default", "com.nyx.nyxchat.ui.welcome.WelcomeScreen", "First screen of a new install: the promise of the app and the way in by linking to an existing account.")) { mode ->
            Stage(component, mode) { WelcomeScreen(nav) }
        }
        for ((state, entered, status, error) in listOf(
            PinCase("set", "123", null, false),
            PinCase("confirm", "12", "confirm", false),
            PinCase("mismatch", "", null, true),
        )) {
            capture(Shot("onboarding", "pin-setup", state, "com.nyx.nyxchat.ui.pinsetup.PinSetupContent", "Choosing the PIN that protects the app: a six digit pad, then the same PIN once more to confirm.")) { mode ->
                Stage(component, mode) {
                    PinSetupContent(
                        title = stringResource(R.string.pin_setup_main_title),
                        subtitle = stringResource(R.string.pin_setup_main_description),
                        enteredPin = entered,
                        isError = error,
                        errorMessage = stringResource(R.string.pin_setup_mismatch_error),
                        statusMessage = if (status != null) stringResource(R.string.pin_setup_confirm_instruction) else null,
                        onDigitPressed = {},
                        onBackspacePressed = {},
                    )
                }
            }
        }
        capture(Shot("onboarding", "privacy-level", "default", "com.nyx.nyxchat.ui.privacylevel.PrivacyLevelSetupScreen", "Choosing how much anonymity to trade for convenience: Standard, Medium or Maximum.")) { mode ->
            Stage(component, mode) { PrivacyLevelSetupScreen(nav) }
        }
        val joinCases = listOf(
            "qr" to LinkJoinUiState(step = JoinStep.SHOWING_CODE, qr = fakeQr()),
            "waiting" to LinkJoinUiState(step = JoinStep.PAIRED),
            "importing" to LinkJoinUiState(step = JoinStep.IMPORTING),
            "refused" to LinkJoinUiState(step = JoinStep.REFUSED),
            "failed" to LinkJoinUiState(step = JoinStep.FAILED),
        )
        for ((state, ui) in joinCases) {
            var model: LinkJoinViewModel? = null
            capture(
                Shot("onboarding", "link-join", state, "com.nyx.nyxchat.ui.transfer.LinkJoinScreen", "Joining an existing account as a linked device: this screen shows the code the main device scans, then waits while the account arrives."),
                act = { forceState(model!!, ui) },
            ) { mode ->
                Stage(component, mode) {
                    val viewModel = remember { component.viewModel(LinkJoinViewModel::class.java).also { model = it } }
                    LinkJoinScreen(nav, viewModel = viewModel)
                }
            }
        }
    }

    @Test
    fun lock() {
        val component = lockWorld.component
        capture(Shot("lock", "lock-screen", "default", "com.nyx.nyxchat.ui.login.LogInScreen", "The PIN pad shown whenever the app starts or locks: the person unlocks their account with the PIN.")) { mode ->
            Stage(component, mode) { LogInScreen(NavigationHandlerImpl(), routeToResume = { null }) }
        }
    }

    @Test
    fun homeEmpty() {
        val component = emptyWorld.component
        capture(Shot("home", "chat-list", "empty", "com.nyx.nyxchat.desktop.DesktopRoot", "The signed-in window with no conversations yet: the list on the left, an empty pane on the right.")) { mode ->
            ShellStage(component, mode, null)
        }
    }

    @Test
    fun home() {
        val component = account.component
        val shot = { screen: String, state: String, description: String ->
            Shot("home", screen, state, "com.nyx.nyxchat.desktop.DesktopRoot", description)
        }
        capture(shot("chat-list", "items", "Two-pane window: the chat list with pinned, unread, muted, draft, group, pending and Note to Self rows, and nothing open on the right.")) { mode ->
            ShellStage(component, mode, null)
        }
        capture(shot("chat-list", "search", "The chat list in search mode, opened by the quick switcher shortcut."), act = {
            component.shellCommands.requestChatListSearch(ChatListSearch.QUICK_SWITCH)
        }) { mode -> ShellStage(component, mode, null) }
    }

    @Test
    fun chat() {
        val component = account.component
        openChat(component, Fake.alexChat, "conversation", "direct", "A one to one chat: text, a reply, a picture, a voice note, a file, reactions and a message still sending.") {}
        openChat(component, Fake.teamChat, "conversation", "group", "A group chat: sender names above each person's bubbles.") {}
        openChat(component, Fake.alexChat, "composer", "typed", "The composer with a draft typed into it: the send button is active.") {
            onNode(hasSetTextAction()).performTextInput("Almost there, one more thing to check")
        }
        openChat(component, Fake.alexChat, "search-in-chat", "open", "Searching inside the open chat (the in-chat search shortcut).") {
            component.shellCommands.chatSearches.tryEmit(Unit)
        }
        openChat(component, "chat-note", "conversation", "note-to-self", "The Note to Self chat: notes that stay on the account's own devices.") {}
    }

    private fun openChat(component: DesktopComponent, id: String, screen: String, state: String, description: String, extra: SkikoComposeUiTest.() -> Unit) {
        capture(Shot("chat", screen, state, "com.nyx.nyxchat.ui.chat.ChatScreen", description), act = { extra() }) { mode ->
            PaneStage(component, mode, Destinations.chatRoute(id))
        }
    }

    @Test
    fun settings() {
        val component = account.component
        capture(Shot("settings", "settings", "pane", "com.nyx.nyxchat.ui.settings.SettingsScreen", "Settings opened in the right pane of the two-pane window.")) { mode ->
            if (PHONE) PhoneShell(component, mode, com.nyx.nyxchat.ui.components.BottomNavItem.SETTINGS) else PaneStage(component, mode, SETTINGS_PANE)
        }
        capture(
            Shot("settings", "settings", "full-page", "com.nyx.nyxchat.ui.settings.SettingsScreen", "The whole Settings page in one tall frame: profile, privacy, security, notifications, appearance, chat options and about."),
            heightDp = 2600,
        ) { mode -> Stage(component, mode) { SettingsScreen(NavigationHandlerImpl(), onBack = {}) } }
    }

    @Test
    fun panes() = paneShots(account.component)

    @Test
    fun surfaces() = surfaceShots(account.component)

    @Test
    fun notRendered() {
        val androidOnly = "The phone screen is an Android-only composable in app/src/main (it needs the Activity, the camera or BuildConfig), which the JVM render harness cannot host."
        val skipped = if (PHONE) listOf(
            Shot("contacts-invites", "new-contact-qr", "show", "com.nyx.nyxchat.ui.NewConversationRoutes", "Showing the QR code of the account to a new contact.") to androidOnly,
            Shot("contacts-invites", "new-contact-qr", "scan", "com.nyx.nyxchat.ui.qrscan.QrScanSection", "Scanning a contact's QR code with the camera.") to androidOnly,
            Shot("contacts-invites", "one-time-word-code", "default", "com.nyx.nyxchat.ui.NewConversationRoutes", "The QR code spelled as words for a one-time contact swap.") to androidOnly,
            Shot("settings", "subscription-paywall", "default", "com.nyx.nyxchat.ui.paywall.PaywallScreen", "The subscription plans with the trial offer.") to androidOnly,
            Shot("home", "calls-tab", "default", "com.nyx.nyxchat.ui.calls.CallsScreen", "The calls tab: the call log.") to androidOnly,
            Shot("calls", "screen-share-picker", "default", "com.nyx.nyxchat.ui.call.ScreenShareControl", "Choosing what to share: on the phone this is the system's screen capture consent, not an app screen.") to "The system dialog is not part of the app.",
        ) else emptyList()
        skipped.forEach { (shot, reason) -> Export.skipped(shot, reason) }
    }

    @Test
    fun calls() = callShots(account.component)

    @Test
    fun more() = moreShots(account.component)

    @Test
    fun components() {
        val component = account.component
        capture(Shot("components", "glass-button", "sizes", "com.nyx.nyxchat.ui.components.GlassButton", "The primary button in its sizes, with a trailing arrow, without one, round and disabled.")) { mode ->
            Stage(component, mode) {
                Column(Modifier.padding(40.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    GlassButton("Continue", {}, ButtonSize.Large)
                    GlassButton("Continue", {}, ButtonSize.Medium)
                    GlassButton("Continue", {}, ButtonSize.Small, icon = null)
                    GlassButton("Disabled", {}, ButtonSize.Medium, enabled = false)
                    GlassButton("", {}, ButtonSize.Medium, isRound = true)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip("All", true, {})
                        FilterChip("Unread", false, {})
                        FilterChip("Groups", false, {})
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        BadgeCount(3)
                        BadgeCount(12)
                    }
                }
            }
        }
        capture(Shot("components", "text-field", "states", "com.nyx.nyxchat.ui.components.GlassTextField", "The glass text field empty, filled, with an error and disabled.")) { mode ->
            Stage(component, mode) {
                Column(Modifier.padding(40.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    GlassTextField("", {}, "Display name")
                    GlassTextField("Alex", {}, "Display name")
                    GlassTextField("Alex", {}, "Display name", isError = true, supportingText = "That name is taken")
                    GlassTextField("Alex", {}, "Display name", enabled = false)
                }
            }
        }
        capture(Shot("components", "error-banner", "with-action", "com.nyx.nyxchat.ui.components.ErrorBanner", "A full-width banner that reports a problem and offers one action.")) { mode ->
            Stage(component, mode) { ErrorBanner("Could not reach the server", actionLabel = "Retry", onAction = {}) }
        }
    }

    private data class PinCase(val state: String, val entered: String, val status: String?, val error: Boolean)

    companion object {
        private lateinit var fresh: World
        private lateinit var lockWorld: World
        private lateinit var emptyWorld: World
        private lateinit var account: World

        @JvmStatic
        @BeforeClass
        fun start() {
            assumeTrue(Export.enabled)
            Export.reset()
            fresh = World("fresh")
            lockWorld = World("lock").also {
                it.open()
                it.restart()
            }
            emptyWorld = World("empty").also { it.open() }
            account = World("account").also {
                it.open()
                it.seed()
            }
        }

        @JvmStatic
        @AfterClass
        fun finish() {
            if (!Export.enabled) return
            listOf(fresh, lockWorld, emptyWorld, account).forEach { runCatching { it.close() } }
        }

        private fun forceState(model: LinkJoinViewModel, ui: LinkJoinUiState) {
            val field = LinkJoinViewModel::class.java.getDeclaredField("_uiState").also { it.isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            (field.get(model) as MutableStateFlow<LinkJoinUiState>).value = ui
        }

        /** A code-shaped grid of modules, made up here: it decodes to nothing. */
        private fun fakeQr(): QrBitmap {
            val modules = 33
            val scale = 8
            val side = modules * scale
            fun finder(x: Int, y: Int): Boolean? {
                for ((ox, oy) in listOf(0 to 0, modules - 7 to 0, 0 to modules - 7)) {
                    val dx = x - ox
                    val dy = y - oy
                    if (dx in 0..6 && dy in 0..6) return dx == 0 || dy == 0 || dx == 6 || dy == 6 || (dx in 2..4 && dy in 2..4)
                }
                return null
            }
            val pixels = IntArray(side * side) { index ->
                val x = index % side / scale
                val y = index / side / scale
                val dark = finder(x, y) ?: (((x * 31 + y * 17) xor (x * y)) % 3 == 0)
                if (dark) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
            }
            return QrBitmap(side, pixels)
        }
    }
}

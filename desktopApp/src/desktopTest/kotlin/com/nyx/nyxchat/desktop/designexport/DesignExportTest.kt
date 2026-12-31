package com.nyx.nyxchat.desktop.designexport

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.desktop.MacTitleBarHeight
import com.nyx.nyxchat.desktop.SETTINGS_PANE
import com.nyx.nyxchat.desktop.di.DesktopComponent
import com.nyx.nyxchat.desktop.shell.ShortcutCommand
import com.nyx.nyxchat.domain.devices.HistoryState
import com.nyx.nyxchat.domain.devices.JoinProblem
import com.nyx.nyxchat.domain.devices.JoinStep
import com.nyx.nyxchat.domain.devices.LinkRefusal
import com.nyx.nyxchat.domain.model.Language
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.common.QrBitmap
import com.nyx.nyxchat.ui.components.BadgeCount
import com.nyx.nyxchat.ui.components.ErrorBanner
import com.nyx.nyxchat.ui.components.FilterChip
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.GlassTextField
import com.nyx.nyxchat.ui.navigation.NavigationHandlerImpl
import com.nyx.nyxchat.ui.pinsetup.PinSetupUiState
import com.nyx.nyxchat.ui.privacylevel.PrivacyLevelSetupUiState
import com.nyx.nyxchat.ui.settings.SettingsScreen
import com.nyx.nyxchat.ui.setup.AppearanceWindow
import com.nyx.nyxchat.ui.setup.LinkWindowContent
import com.nyx.nyxchat.ui.setup.LocalSetupTopInset
import com.nyx.nyxchat.ui.setup.PinSetupWindowContent
import com.nyx.nyxchat.ui.setup.PrivacyLevelWindow
import com.nyx.nyxchat.ui.setup.PrivacyLevelWindowContent
import com.nyx.nyxchat.ui.setup.SetupWindowHeight
import com.nyx.nyxchat.ui.setup.SetupWindowWidth
import com.nyx.nyxchat.ui.setup.WelcomeWindow
import com.nyx.nyxchat.ui.setup.WelcomeWindowContent
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.transfer.LinkJoinUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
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
        val nav = NavigationHandlerImpl()
        setupShot("welcome", "default", "WelcomeWindow", "First screen of a new install: the promise of the app and the way in by linking to an existing account.") { WelcomeWindow(nav) }
        val languages = listOf("English", "العربية", "Deutsch", "Español", "فارسی", "Français", "Italiano", "日本語", "한국어", "Português", "Русский", "Srpski", "中文")
            .mapIndexed { index, name -> Language("$index", name, isSelected = index == 0) }
        setupShot("welcome", "language", "WelcomeWindow", "The menu of the languages over the first screen.") {
            WelcomeWindowContent(languages, "English", menuOpen = true, {}, {}, {}, {}, {})
        }
        for ((state, ui) in listOf(
            "set" to PinSetupUiState(currentPin = "123"),
            "confirm" to PinSetupUiState(confirmPin = "12", isConfirmationStep = true),
            "mismatch" to PinSetupUiState(confirmPin = "123456", isConfirmationStep = true, isError = true),
        )) {
            setupShot("pin-setup", state, "PinSetupWindow", "Choosing the PIN that protects the app, typed on the keyboard, then the same PIN once more to confirm.") {
                PinSetupWindowContent(ui, {}, {}, {}, {})
            }
        }
        setupShot("privacy-level", "default", "PrivacyLevelWindow", "Choosing how much anonymity to trade for convenience: Standard, Medium or Maximum.") { PrivacyLevelWindow(nav) }
        setupShot("privacy-level", "failed", "PrivacyLevelWindow", "The level could not be stored.") {
            PrivacyLevelWindowContent(PrivacyLevelSetupUiState(selected = PrivacyLevel.TOR, failed = true), {}, {})
        }
        setupShot("appearance", "default", "AppearanceWindow", "Choosing the look: dark, light or the system's.") { AppearanceWindow(nav) }
        for ((state, ui) in listOf(
            "making" to LinkJoinUiState(),
            "code" to LinkJoinUiState(step = JoinStep.SHOWING_CODE, qr = fakeQr()),
            "code-failed" to LinkJoinUiState(step = JoinStep.FAILED, codeFailed = true),
            "receiving" to LinkJoinUiState(step = JoinStep.PAIRED),
            "preparing" to LinkJoinUiState(step = JoinStep.MINTING),
            "messages" to LinkJoinUiState(step = JoinStep.DONE, history = HistoryState.RECEIVING),
            "messages-waiting" to LinkJoinUiState(step = JoinStep.DONE, history = HistoryState.WAITING),
            "messages-unreachable" to LinkJoinUiState(step = JoinStep.DONE, history = HistoryState.UNREACHABLE),
            "messages-blocked" to LinkJoinUiState(step = JoinStep.DONE, history = HistoryState.BLOCKED),
            "messages-on-click" to LinkJoinUiState(step = JoinStep.DONE, history = HistoryState.ON_TAP),
            "messages-no-space" to LinkJoinUiState(step = JoinStep.DONE, history = HistoryState.NO_SPACE),
            "failed" to LinkJoinUiState(step = JoinStep.FAILED),
            "outdated" to LinkJoinUiState(step = JoinStep.FAILED, problem = JoinProblem.OUTDATED),
            "no-space" to LinkJoinUiState(step = JoinStep.FAILED, problem = JoinProblem.NO_SPACE),
        ) + LinkRefusal.entries.map { "refused-${it.name.lowercase()}" to LinkJoinUiState(step = JoinStep.REFUSED, refusal = it) }) {
            setupShot("link", state, "LinkWindow", "Joining an existing account as a linked device: the code the main device scans, then the account on its way, or why it does not come.") {
                LinkWindowContent(ui, {}, {}, {}, {}, {})
            }
        }
    }

    /** One step of the setup in its own small window, under the room the window buttons of macOS take. */
    private fun setupShot(screen: String, state: String, component: String, description: String, content: @Composable () -> Unit) = capture(
        Shot("onboarding", screen, state, "com.nyx.nyxchat.ui.setup.$component", description),
        heightDp = SetupWindowHeight.value.toInt(),
        widthDp = SetupWindowWidth.value.toInt(),
    ) { mode -> Stage(fresh.component, mode) { CompositionLocalProvider(LocalSetupTopInset provides MacTitleBarHeight, content = content) } }

    @Test
    fun lock() = lockShots(lockWorld.component)

    @Test
    fun media() = mediaShots(mediaWorld)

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
        capture(shot("chat-list", "search", "The search of the chat list: the chats by name, then the messages."), act = {
            onNodeWithContentDescription("Search").performTextInput("sam")
        }) { mode -> ShellStage(component, mode, null) }
        capture(shot("chat-list", "search-nothing", "A search that finds no chat and no message."), act = {
            onNodeWithContentDescription("Search").performTextInput("turbine")
        }) { mode -> ShellStage(component, mode, null) }
        capture(shot("chat-list", "row-menu", "The menu of a chat, opened with the secondary button: only that chat stays sharp."), act = {
            onNodeWithText("Alex").performMouseInput { rightClick() }
        }) { mode -> ShellStage(component, mode, null) }
        capture(shot("chat-list", "new-menu", "The menu that starts something new: only its button stays sharp."), act = {
            onNodeWithContentDescription("Start a new conversation").performClick()
        }) { mode -> ShellStage(component, mode, null) }
        capture(shot("go-to-chat", "typed", "Go to chat, opened by its shortcut, with a letter typed into it."), act = {
            component.shellCommands.run(ShortcutCommand.QuickSwitcher)
            waitForIdle()
            onNodeWithContentDescription("Go to chat").performTextInput("a")
        }) { mode -> ShellStage(component, mode, null) }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun callLog() {
        // The rail and the rows navigate on the thread that clicks, which the navigation takes only for the main one
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val world = World("calls").apply {
            open()
            seedCalls()
        }
        val shot = { state: String, description: String ->
            Shot("calls", "call-log", state, "com.nyx.nyxchat.desktop.DesktopRoot", description)
        }
        val log: SkikoComposeUiTest.() -> Unit = {
            onNodeWithText("Calls").performClick()
            settle()
        }
        val contact: SkikoComposeUiTest.() -> Unit = {
            log()
            onAllNodesWithText("Daniel Moreau").onFirst().performClick()
        }
        capture(shot("list", "The calls of the last days by day, with nothing chosen on the right."), act = log) { mode ->
            ShellStage(world.component, mode, null)
        }
        capture(shot("contact", "The calls with one contact beside the list, with the chat and the two kinds of call above them."), act = contact) { mode ->
            ShellStage(world.component, mode, null)
        }
        capture(shot("contact-narrow", "The same page filling a narrow window, with the way back to the list."), widthDp = 700, act = contact) { mode ->
            ShellStage(world.component, mode, null)
        }
        capture(shot("empty", "The Calls section before the first call."), act = log) { mode ->
            ShellStage(emptyWorld.component, mode, null)
        }
        world.close()
        Dispatchers.resetMain()
    }

    @Test
    fun chat() {
        val component = account.component
        openChat(component, Fake.alexChat, "conversation", "direct", "A one to one chat: text, a reply, a picture, a voice note, a file, reactions and a message still sending.") {}
        openChat(component, Fake.teamChat, "conversation", "group", "A group chat: sender names above each person's bubbles.") {}
        openChat(component, Fake.alexChat, "composer", "typed", "The composer with a draft typed into it: the send button is active.") {
            onAllNodes(hasSetTextAction()).onLast().performTextReplacement("Almost there, one more thing to check")
        }
        openChat(component, Fake.alexChat, "search-in-chat", "open", "Searching inside the open chat (the in-chat search shortcut).") {
            component.shellCommands.chatSearches.tryEmit(Unit)
            waitForIdle()
            onNodeWithContentDescription("Search in this conversation").performTextReplacement("the")
            mainClock.advanceTimeBy(1_000)
        }
        val messageMenu: SkikoComposeUiTest.() -> Unit = {
            onAllNodesWithText("Sounds good, I will update the file tonight.").onLast().performMouseInput { rightClick() }
            waitForIdle()
        }
        openChat(component, Fake.alexChat, "message-menu", "open", "The menu of one message, opened with the secondary button: only that message stays sharp.", messageMenu)
        openChat(component, Fake.alexChat, "message-menu", "delete", "The choice of how a message is deleted.") {
            messageMenu()
            onNodeWithText("Delete").performClick()
        }
        openChat(component, Fake.alexChat, "message-menu", "forward", "The chats a message is forwarded to.") {
            messageMenu()
            onNodeWithText("Forward").performClick()
        }
        openChat(component, Fake.alexChat, "message-menu", "select", "Choosing several messages.") {
            messageMenu()
            onNodeWithText("Select messages").performClick()
        }
        val more: SkikoComposeUiTest.() -> Unit = { onNodeWithContentDescription("More options").performClick() }
        openChat(component, Fake.alexChat, "chat-menu", "direct", "The menu of a one to one chat, under its button.", more)
        openChat(component, Fake.teamChat, "chat-menu", "group", "The menu of a group, under its button.", more)
        openChat(component, Fake.alexChat, "timer", "open", "The dialog with the disappearing-messages timer of a chat.") {
            more()
            onNodeWithText("Disappearing messages").performClick()
        }
        openChat(component, Fake.alexChat, "contact-info", "open", "The dialog about a contact.") {
            more()
            onNodeWithText("Contact info").performClick()
        }
        openChat(component, "chat-note", "conversation", "note-to-self", "The Note to Self chat: notes that stay on the account's own devices.") {}
        capture(Shot("chat", "conversation", "narrow", "com.nyx.nyxchat.ui.chat.ChatScreen", "A chat that fills a narrow window: a way back stands beside the window buttons."), widthDp = 480) { mode ->
            ShellStage(component, mode, Destinations.chatRoute(Fake.alexChat))
        }
    }

    private fun openChat(component: DesktopComponent, id: String, screen: String, state: String, description: String, extra: SkikoComposeUiTest.() -> Unit) {
        capture(Shot("chat", screen, state, "com.nyx.nyxchat.ui.chat.ChatScreen", description), act = { extra() }) { mode ->
            ShellStage(component, mode, Destinations.chatRoute(id))
        }
    }

    @Test
    fun settings() {
        val component = account.component
        capture(Shot("settings", "settings", "pane", "com.nyx.nyxchat.ui.settings.SettingsScreen", "Settings opened in the right pane of the two-pane window.")) { mode ->
            if (PHONE) PhoneShell(component, mode, com.nyx.nyxchat.ui.components.BottomNavItem.SETTINGS) else PaneStage(component, mode, SETTINGS_PANE)
        }
        if (PHONE) {
            capture(
                Shot("settings", "settings", "full-page", "com.nyx.nyxchat.ui.settings.SettingsScreen", "The whole Settings page in one tall frame: profile, privacy, security, notifications, appearance, chat options and about."),
                heightDp = 2600,
            ) { mode -> Stage(component, mode) { SettingsScreen(NavigationHandlerImpl(), onBack = {}) } }
        }
    }

    @Test
    fun settingsSection() {
        if (!PHONE) settingsShots(account.component)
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
    fun states() {
        account.seedCalls()
        stateShots(account.component)
    }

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
        capture(Shot("components", "error-banner", "default", "com.nyx.nyxchat.ui.components.ErrorBanner", "A full-width card that reports a problem on the page it is part of.")) { mode ->
            Stage(component, mode) { ErrorBanner("Could not delete the account") }
        }
    }

    companion object {
        private lateinit var fresh: World
        private lateinit var lockWorld: World
        private lateinit var emptyWorld: World
        private lateinit var account: World
        private lateinit var mediaWorld: World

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
            mediaWorld = World("media").also {
                it.open()
                it.seed()
                it.seedMedia()
            }
        }

        @JvmStatic
        @AfterClass
        fun finish() {
            if (!Export.enabled) return
            listOf(fresh, lockWorld, emptyWorld, account, mediaWorld).forEach { runCatching { it.close() } }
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

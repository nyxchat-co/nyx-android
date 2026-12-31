@file:OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)

package com.nyx.nyxchat.desktop.designexport

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocusable
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import com.nyx.nyxchat.desktop.di.DesktopComponent
import com.nyx.nyxchat.desktop.shell.MainWindow
import com.nyx.nyxchat.desktop.shell.openInPane
import com.nyx.nyxchat.desktop.shell.openSection
import com.nyx.nyxchat.domain.model.ConnectionIndicator
import com.nyx.nyxchat.domain.model.ThemeMode
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.backup.SupersededScreen
import com.nyx.nyxchat.ui.backup.SupersededViewModel
import com.nyx.nyxchat.ui.components.BottomNavItem
import com.nyx.nyxchat.ui.components.ConnectionStrip
import com.nyx.nyxchat.ui.devices.MainReplacedScreen
import com.nyx.nyxchat.ui.devices.MainReplacedViewModel
import com.nyx.nyxchat.ui.navigation.NavigationHandlerImpl
import com.nyx.nyxchat.ui.update.UpdateRequiredSheet
import java.util.Locale
import kotlinx.coroutines.flow.first

private const val MAIN = "com.nyx.nyxchat.desktop.shell.MainWindow"
private const val OWN = "Sounds good, I will update the file tonight."

/** The main window, with [then] done to its pane once it is there. */
@Composable
private fun WindowStage(
    component: DesktopComponent,
    mode: ThemeMode,
    language: Locale? = null,
    banners: @Composable () -> Unit = {},
    then: (NavHostController) -> Unit = {},
) {
    Stage(component, mode, language) {
        val navigation = remember { NavigationHandlerImpl() }
        val pane = rememberNavController()
        MainWindow(navigation, component.shellCommands, component.observeUnreadCount(), pane, topInset = 40.dp, banners = banners)
        LaunchedEffect(Unit) {
            pane.currentBackStackEntryFlow.first()
            then(pane)
        }
    }
}

private fun chatPane(id: String): (NavHostController) -> Unit = { it.openInPane(Destinations.chatRoute(id)) }

internal fun stateShots(component: DesktopComponent) {
    fun shot(
        screen: String,
        state: String,
        description: String,
        widthDp: Int = 1280,
        heightDp: Int = 800,
        act: SkikoComposeUiTest.() -> Unit = {},
        content: @Composable (ThemeMode) -> Unit,
    ) = capture(Shot("states", screen, state, MAIN, description), heightDp = heightDp, widthDp = widthDp, act = act, content = content)

    shot("small", "list", "A narrow window with nothing open.", widthDp = 480) { WindowStage(component, it) }
    shot("small", "chat", "A narrow window with a chat.", widthDp = 480) { WindowStage(component, it, then = chatPane(Fake.alexChat)) }

    val network = @Composable { ConnectionStrip(ConnectionIndicator.WAITING_FOR_NETWORK, onOpenTorSettings = {}) }
    val tor = @Composable { ConnectionStrip(ConnectionIndicator.TOR_STALLED, onOpenTorSettings = {}) }
    shot("strip", "no-network", "The strip while there is no network.") { WindowStage(component, it, banners = network, then = chatPane(Fake.alexChat)) }
    shot("strip", "tor", "The strip while Tor is slow.") { WindowStage(component, it, banners = tor) }
    shot("strip", "narrow", "The strip over a chat in a narrow window.", widthDp = 480) { WindowStage(component, it, banners = tor, then = chatPane(Fake.alexChat)) }

    shot("statement", "phone-changed", "The phone of a linked computer was replaced.") { mode ->
        Stage(component, mode) { MainReplacedScreen(viewModel = remember { component.viewModel(MainReplacedViewModel::class.java) }) }
    }
    shot("statement", "moved", "The account moved to another computer.") { mode ->
        Stage(component, mode) { SupersededScreen(viewModel = remember { component.viewModel(SupersededViewModel::class.java) }) }
    }
    shot("statement", "update", "This version can no longer connect.") { mode -> Stage(component, mode) { UpdateRequiredSheet(true, {}, {}) } }

    val archive: SkikoComposeUiTest.() -> Unit = { onNodeWithText("Archived", substring = true).performClick() }
    shot("archive", "list", "The archive in the list's column.", heightDp = 1000, act = archive) { WindowStage(component, it) }
    shot("archive", "open-chat", "The archive beside an open chat.", heightDp = 1000, act = archive) { WindowStage(component, it, then = chatPane(Fake.alexChat)) }

    shot("group", "add-members", "Who is added to a group, over its chat.") {
        WindowStage(component, it) { pane ->
            chatPane(Fake.teamChat)(pane)
            pane.navigate(Destinations.groupMembersRoute(Fake.teamChat))
        }
    }

    // The name of the group over its chat; the list's row holds the same words and comes first
    val members: SkikoComposeUiTest.() -> Unit = { onAllNodesWithText("Design team").onLast().performClick() }
    shot("group", "members", "Who is in a group.", act = members) { WindowStage(component, it, then = chatPane(Fake.teamChat)) }

    fun menuOf(message: String, choice: String): SkikoComposeUiTest.() -> Unit = {
        // The text itself: the row around it takes the whole width, and its middle may miss the bubble
        onAllNodesWithText(message, useUnmergedTree = true).onLast().performMouseInput { rightClick() }
        waitForIdle()
        onNodeWithText(choice).performClick()
    }
    shot("chat", "reply", "A message being answered.", act = menuOf(OWN, "Reply")) { WindowStage(component, it, then = chatPane(Fake.alexChat)) }
    // With the text changed, which is when there is something to save
    val editing: SkikoComposeUiTest.() -> Unit = {
        menuOf("Perfect.", "Edit")()
        waitForIdle()
        onNode(hasSetTextAction() and hasText("Perfect.")).performTextReplacement("Perfect, see you then.")
    }
    shot("chat", "edit", "A message being edited.", heightDp = 1000, act = editing) { WindowStage(component, it, then = chatPane(Fake.alexChat)) }
    shot(
        "chat", "focused", "A message that has the keyboard.",
        act = { onAllNodes(isFocusable() and hasAnyDescendant(hasText(OWN)), useUnmergedTree = true).onLast().performSemanticsAction(SemanticsActions.RequestFocus) },
    ) { WindowStage(component, it, then = chatPane(Fake.alexChat)) }

    val arabic = Locale.forLanguageTag("ar")
    shot("arabic", "list", "The list, right to left.") { WindowStage(component, it, arabic) }
    shot("arabic", "chat", "A chat, right to left.") { WindowStage(component, it, arabic, then = chatPane(Fake.alexChat)) }
    shot("arabic", "menu", "A message's menu, right to left.", act = { onAllNodesWithText(OWN).onLast().performMouseInput { rightClick() } }) {
        WindowStage(component, it, arabic, then = chatPane(Fake.alexChat))
    }
    shot("arabic", "dialog", "A dialog, right to left.") {
        WindowStage(component, it, arabic) { pane ->
            chatPane(Fake.teamChat)(pane)
            pane.navigate(Destinations.groupMembersRoute(Fake.teamChat))
        }
    }
    shot("arabic", "settings", "Settings, right to left.") { WindowStage(component, it, arabic) { pane -> pane.openSection(BottomNavItem.SETTINGS) } }
    shot("arabic", "calls", "The calls section, right to left.") { WindowStage(component, it, arabic) { pane -> pane.openSection(BottomNavItem.CALLS) } }
    shot("arabic", "narrow", "A chat in a narrow window, right to left.", widthDp = 480) { WindowStage(component, it, arabic, then = chatPane(Fake.alexChat)) }
}

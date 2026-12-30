package com.nyx.nyxchat.desktop.shell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.savedstate.read
import com.nyx.nyxchat.desktop.SETTINGS_PANE
import com.nyx.nyxchat.desktop.paneDestinations
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.components.BottomNavItem
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.window.ChatListPane
import com.nyx.nyxchat.ui.window.NothingOpen
import com.nyx.nyxchat.ui.window.WindowChatLook
import com.nyx.nyxchat.ui.window.WindowMenuHost
import com.nyx.nyxchat.ui.window.WindowMenuState
import com.nyx.nyxchat.ui.window.WindowRail
import kotlinx.coroutines.flow.Flow

/**
 * The window of a signed-in account: the rail, the chats and what is open.
 *
 * @param topInset the room of window buttons that lie over the rail
 */
@Composable
internal fun MainWindow(
    navigationHandler: NavigationHandler,
    commands: ShellCommands,
    unreadCount: Flow<Int>,
    paneNavigation: NavHostController,
    modifier: Modifier = Modifier,
    topInset: Dp = 0.dp,
) {
    val menu = remember { WindowMenuState() }
    val unread by unreadCount.collectAsState(0)
    var hasChats by remember { mutableStateOf(false) }
    val entry by paneNavigation.currentBackStackEntryAsState()
    val inSettings = remember(entry) { paneNavigation.holdsSettings() }
    val keys = remember { listOf(if (System.getProperty("os.name").startsWith("Mac")) "Cmd" else "Ctrl", "K") }
    WindowMenuHost(menu, modifier) {
        TwoPaneShell(
            rail = {
                WindowRail(
                    selected = if (inSettings) BottomNavItem.SETTINGS else BottomNavItem.CHATS,
                    unread = unread,
                    onSelect = { item ->
                        if (item == BottomNavItem.SETTINGS) paneNavigation.openInPane(SETTINGS_PANE) else if (inSettings) commands.requestList()
                    },
                    topInset = topInset,
                )
            },
            list = { ChatListPane(entry?.chatId(), hiltViewModel(), hiltViewModel(), onHasChats = { hasChats = it }) },
            pane = { paneDestinations(navigationHandler, paneNavigation, commands::requestList) },
            paneFrame = { alone, content ->
                val underButtons = alone && topInset > 0.dp
                val isChat = entry?.chatId() != null
                WindowChatLook(alone, windowButtons = if (underButtons) WindowButtonsWidth else 0.dp) {
                    // A chat makes room beside the window buttons, any other screen under them
                    Box(Modifier.padding(top = if (underButtons && !isChat) topInset else 0.dp)) { content() }
                }
            },
            nothingOpen = { NothingOpen(hasChats, keys) },
            paneNavigation = paneNavigation,
            showList = commands.showList,
        )
    }
}

/** The room the three window buttons of macOS take from the start edge. */
private val WindowButtonsWidth = 72.dp

/** The chat this entry of the right pane shows, or null when it shows something else. */
internal fun NavBackStackEntry.chatId(): String? = takeIf { destination.route?.startsWith("${Destinations.CHAT}/") == true }
    ?.arguments?.read { getStringOrNull("conversationId") }

/** Whether Settings, or a page opened from it, is in the right pane. */
private fun NavHostController.holdsSettings(): Boolean = try {
    getBackStackEntry(SETTINGS_PANE)
    true
} catch (_: IllegalArgumentException) {
    false
}

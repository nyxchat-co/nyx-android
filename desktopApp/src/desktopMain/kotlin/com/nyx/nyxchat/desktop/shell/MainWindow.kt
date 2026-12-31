package com.nyx.nyxchat.desktop.shell

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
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
import com.nyx.nyxchat.desktop.call.PaneUnderCall
import com.nyx.nyxchat.desktop.call.ShareWindowWithCall
import com.nyx.nyxchat.desktop.paneDestinations
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.call.LocalCallPlace
import com.nyx.nyxchat.ui.chats.ChatsViewModel
import com.nyx.nyxchat.ui.components.BottomNavItem
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.toroffer.StandardOfferHost
import com.nyx.nyxchat.ui.window.ArchivedListPane
import com.nyx.nyxchat.ui.window.CallListPane
import com.nyx.nyxchat.ui.window.ChatListPane
import com.nyx.nyxchat.ui.window.GoToChat
import com.nyx.nyxchat.ui.window.NothingOpen
import com.nyx.nyxchat.ui.window.WindowChatLook
import com.nyx.nyxchat.ui.window.WindowMenuHost
import com.nyx.nyxchat.ui.window.WindowMenuState
import com.nyx.nyxchat.ui.window.WindowRail
import com.nyx.nyxchat.ui.window.WindowStrips
import com.nyx.nyxchat.ui.window.settings.SettingsListPane
import com.nyx.nyxchat.ui.window.settings.SettingsTopic
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.onEach

/**
 * The window of a signed-in account: the rail, the list of its section and what is open.
 *
 * @param topInset the room of window buttons that lie over the rail
 * @param banners the strips over the list and the open screen
 */
@Composable
internal fun MainWindow(
    navigationHandler: NavigationHandler,
    commands: ShellCommands,
    unreadCount: Flow<Int>,
    paneNavigation: NavHostController,
    modifier: Modifier = Modifier,
    topInset: Dp = 0.dp,
    banners: @Composable () -> Unit = {},
) {
    val menu = remember { WindowMenuState() }
    val call = LocalCallPlace.current
    ShareWindowWithCall(paneNavigation, if (topInset > 0.dp) WindowButtonsWidth else 0.dp)
    val unread by unreadCount.collectAsState(0)
    var hasChats by remember { mutableStateOf(false) }
    val entry by paneNavigation.currentBackStackEntryAsState()
    val settings = remember(entry) { paneNavigation.entryOf(SETTINGS_PANE) }
    val section = remember(entry) { paneNavigation.section() }
    val lists = rememberSaveableStateHolder()
    val keys = remember { listOf(if (System.getProperty("os.name").startsWith("Mac")) "Cmd" else "Ctrl", "K") }
    var goingToChat by remember { mutableStateOf(false) }
    // The archive takes the list's place, and what is open stays
    var archive by rememberSaveable { mutableStateOf(false) }
    val showList = remember(commands) { commands.showList.onEach { archive = false } }
    LaunchedEffect(commands) {
        // Every shortcut closes Go to chat; its own opens it when it was not open
        commands.shortcuts.collect {
            goingToChat = it == ShortcutCommand.QuickSwitcher && !goingToChat
            // The search of messages is the chat list's
            if (it == ShortcutCommand.SearchMessages) archive = false
        }
    }
    val route = entry?.destination?.route
    // The member picker lies over its chat, which is still the open one
    val chatId = (if (route == Destinations.GROUP_MEMBERS_ROUTE) paneNavigation.previousBackStackEntry else entry)?.chatId()
    WindowMenuHost(menu, modifier) {
        TwoPaneShell(
            rail = {
                WindowRail(
                    selected = section,
                    unread = unread,
                    // The section already open may lie under a call, which then steps aside as for any other
                    onSelect = {
                        if (it == section && it == BottomNavItem.CHATS) archive = false
                        call.aside = true
                        paneNavigation.openSection(it)
                    },
                    topInset = topInset,
                )
            },
            list = {
                // Each list keeps its place while another is shown
                lists.SaveableStateProvider(if (section == BottomNavItem.CHATS && archive) ARCHIVE_KEY else section) {
                    when (section) {
                        BottomNavItem.CALLS -> CallListPane(
                            entry?.callContactId(),
                            hiltViewModel(),
                            hiltViewModel(),
                            onOpen = {
                                call.aside = true
                                paneNavigation.openCallsOf(it)
                            },
                        )
                        BottomNavItem.SETTINGS -> {
                            // Beside the pane the front page is the profile's; alone, the list marks nothing
                            val front = SettingsTopic.PROFILE.takeUnless { LocalPaneAlone.current }
                            SettingsListPane(
                                open = SettingsTopic.of(entry?.destination?.route) ?: front,
                                viewModel = hiltViewModel(checkNotNull(settings)),
                                onOpen = { paneNavigation.openSettingsPage(it.route) },
                            )
                        }
                        else -> if (archive) {
                            ArchivedListPane(chatId, hiltViewModel(), closesOnEscape = isListRoute(route), onBack = { archive = false })
                        } else {
                            ChatListPane(chatId, hiltViewModel(), hiltViewModel(), hiltViewModel(), onArchive = { archive = true }, onHasChats = { hasChats = it })
                        }
                    }
                }
            },
            pane = { paneDestinations(navigationHandler, paneNavigation) },
            paneFrame = { alone, content ->
                val underButtons = alone && topInset > 0.dp
                val besideButtons = chatId != null || entry?.destination?.route == Destinations.ATTACHMENT_VIEWER_ROUTE
                WindowChatLook(alone, windowButtons = if (underButtons) WindowButtonsWidth else 0.dp) {
                    // A chat and the viewer make room beside the window buttons, any other screen under them
                    PaneUnderCall(alone, Modifier.padding(top = if (underButtons && !besideButtons) topInset else 0.dp), content)
                }
            },
            nothingOpen = { NothingOpen(hasChats, keys) },
            paneNavigation = paneNavigation,
            showList = showList,
            banners = {
                // Without the rail the window buttons lie over the strips, so their text keeps clear of them
                val underButtons = LocalPaneAlone.current && !isListRoute(route) && topInset > 0.dp
                WindowStrips(gutter = if (underButtons) WindowButtonsWidth else 16.dp, content = banners)
            },
        )
    }
    StandardOfferHost()
    if (goingToChat) {
        // The list's own, so a chat opens from here as from a click on its row
        val chats: ChatsViewModel = hiltViewModel()
        val conversations by chats.conversations.collectAsState()
        val state by chats.uiState.collectAsState()
        GoToChat(
            conversations = conversations,
            loaded = !state.isLoadingConversations && !state.conversationsLoadFailed,
            onOpen = { id ->
                chats.selection.exit()
                chats.onConversationClicked(id)
            },
            onDismiss = { goingToChat = false },
        )
    }
}

/** The key the archive's list keeps its place under. */
private const val ARCHIVE_KEY = "archive"

/** The room the three window buttons of macOS take from the start edge. */
private val WindowButtonsWidth = 72.dp

/** The chat this entry of the right pane shows, or null when it shows something else. */
internal fun NavBackStackEntry.chatId(): String? = takeIf { destination.route?.startsWith("${Destinations.CHAT}/") == true }
    ?.arguments?.read { getStringOrNull("conversationId") }

/** The contact whose calls this entry of the right pane shows, or null when it shows something else. */
internal fun NavBackStackEntry.callContactId(): String? = takeIf { destination.route == Destinations.CALL_INFO_ROUTE }
    ?.arguments?.read { getStringOrNull("conversationId") }

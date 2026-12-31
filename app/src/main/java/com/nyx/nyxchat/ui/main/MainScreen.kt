package com.nyx.nyxchat.ui.main

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.backup.BackupReminderRow
import com.nyx.nyxchat.ui.calls.CallsScreen
import com.nyx.nyxchat.ui.chats.ChatsScreen
import com.nyx.nyxchat.ui.chats.ChatsViewModel
import com.nyx.nyxchat.ui.chats.StandardReturnRow
import com.nyx.nyxchat.ui.components.BottomNavItem
import com.nyx.nyxchat.ui.components.BottomNavigation
import com.nyx.nyxchat.ui.components.GlassBackdrop
import com.nyx.nyxchat.ui.components.GlassScene
import com.nyx.nyxchat.ui.modal.rememberGlobalModalManager
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.notification.NotificationTaps
import com.nyx.nyxchat.ui.notification.rememberNotificationRouteHandler
import com.nyx.nyxchat.ui.notification.rememberPendingBackupRequestStore
import com.nyx.nyxchat.ui.notification.rememberPendingNoteRequestStore
import com.nyx.nyxchat.ui.settings.DiagnosticsRows
import com.nyx.nyxchat.ui.settings.SettingsScreen
import com.nyx.nyxchat.ui.settings.SubscriptionSection
import com.nyx.nyxchat.ui.storage.StorageWorkViewModel
import com.nyx.nyxchat.ui.whistles.WhistlesScreen
import com.nyx.nyxchat.utils.logging.Logger
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource

@Composable
fun MainScreen(
    navigationHandler: NavigationHandler,
    viewModel: MainViewModel = hiltViewModel(),
) {
    // Survives a recreation inside the process (a rotation, a theme change), so the tab the user
    // left stays. Not a process death: the new process opens on the PIN with nothing restored
    // (see ProcessInstanceState), and the tab starts at Chats.
    var currentScreen by rememberSaveable { mutableStateOf(BottomNavItem.CHATS) }
    val modalHazeState = remember { HazeState() }
    var isModalActive by remember { mutableStateOf(false) }
    var callsSelecting by remember { mutableStateOf(false) }
    val unreadCount by viewModel.unreadCount.collectAsStateWithLifecycle()

    // Global Modal Manager - Singleton for app-wide modals
    val globalModalManager = rememberGlobalModalManager()
    val inviteModalState by globalModalManager.inviteModalState.collectAsState()
    val acceptInvitationModalState by globalModalManager.acceptInvitationModalState.collectAsState()

    // A tap on a notification lands on the list that shows what it announced, the Chats tab or the
    // Whistles tab, whichever tab the user left open. A tap on the notification of one chat opens that
    // chat, and a tap on the generic "New message", which names no chat, opens the chat with the one
    // unread message once it is in
    NotificationTaps(
        handler = rememberNotificationRouteHandler(),
        awaitUnlocked = viewModel::awaitUnlocked,
        openTab = { currentScreen = it },
        openChat = { chat ->
            currentScreen = BottomNavItem.CHATS
            // The chat may have been hidden since the notification was posted: a hidden one asks its secret code on the list
            val canOpen = viewModel.canOpenChat(chat)
            Logger.i(TAG, if (canOpen) "Chat tap: opening the chat" else "Chat tap: the chat cannot open from a notification")
            if (canOpen) navigationHandler.navigate(Destinations.chatRoute(chat)) { launchSingleTop = true }
        },
        openUnread = {
            currentScreen = BottomNavItem.CHATS
            val chat = viewModel.soleUnreadChat()
            Logger.i(TAG, if (chat != null) "New message tap: opening its chat" else "New message tap: no single unread chat, staying on the list")
            chat?.let { navigationHandler.navigate(Destinations.chatRoute(it)) { launchSingleTop = true } }
        },
    )
    val lifecycleOwner = LocalLifecycleOwner.current
    // A tap on a note's reminder opens the Note to self chat at that note, once the PIN is past: the
    // chat list's own route, so a hidden Note to self still asks its secret code (the Chats tab shows the sheet)
    val noteRequests = rememberPendingNoteRequestStore()
    val noteRequested by noteRequests.awaiting.collectAsStateWithLifecycle(initialValue = false)
    val chatsViewModel: ChatsViewModel = hiltViewModel()
    LaunchedEffect(noteRequested) {
        if (noteRequested) {
            noteRequests.claim()?.let {
                currentScreen = BottomNavItem.CHATS
                chatsViewModel.onNoteReminderTapped(it)
            }
        }
    }
    // A tap on the backup reminder opens Create backup, once the PIN is past
    // (the reminder's non-exported trampoline parked the request; this screen exists only past the PIN)
    val backupRequests = rememberPendingBackupRequestStore()
    val backupRequested by backupRequests.awaiting.collectAsStateWithLifecycle(initialValue = false)
    LaunchedEffect(backupRequested) {
        if (backupRequested && backupRequests.claim()) {
            navigationHandler.navigate(Destinations.BACKUP_CREATE) { launchSingleTop = true }
        }
    }
    // Starts the backup reminder's count and schedules the daily storage work
    hiltViewModel<StorageWorkViewModel>()

    // Each notification stays until the user sees the list that shows it: each time that tab is on
    // screen. HOME is on the back stack only past the PIN, and coming back to the tab from a
    // conversation or from another app counts again.
    LaunchedEffect(currentScreen, lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) { viewModel.onTabShown(currentScreen) }
    }

    val combinedModalActive = isModalActive || inviteModalState.isVisible || acceptInvitationModalState.isVisible

    // The app root keeps every screen clear of the system navigation bar. This screen alone runs on
    // under it, so its glass tab bar reaches the bottom edge instead of stopping above a strip of
    // plain background: it lays itself out that much taller than the room it is given. Nothing
    // above it clips, and the strip it grows into takes no touches the gesture bar would not.
    val systemBarInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .layout { measurable, constraints ->
                val extra = systemBarInset.roundToPx()
                if (extra == 0 || !constraints.hasBoundedHeight) {
                    val placeable = measurable.measure(constraints)
                    return@layout layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                }
                val tall = constraints.maxHeight + extra
                val placeable = measurable.measure(constraints.copy(minHeight = tall, maxHeight = tall))
                layout(placeable.width, constraints.maxHeight) { placeable.place(0, 0) }
            }
            .then(
                if (combinedModalActive) {
                    Modifier.hazeSource(modalHazeState) // Modal blur source at top level
                } else {
                    Modifier
                },
            ),
    ) {
        GlassScene {
            Scaffold(
                containerColor = Color.Transparent,
                bottomBar = {
                    // Selecting calls takes the tab bar away, so no tab can be left with calls still picked
                    if (!callsSelecting) {
                        BottomNavigation(
                            currentScreen = currentScreen,
                            onNavigate = { screen ->
                                currentScreen = screen
                            },
                            badgeCount = unreadCount,
                            modalHazeState = modalHazeState,
                            isModalActive = combinedModalActive,
                            systemBarInset = systemBarInset,
                        )
                    }
                },
            ) { innerPadding ->
                // Tab content intentionally draws *behind* the translucent bottom bar, so the
                // container is not padded. The bar height is handed to each tab screen instead,
                // which uses it as list/FAB bottom spacing.
                val bottomBarHeight = innerPadding.calculateBottomPadding()

                GlassBackdrop(Modifier.fillMaxSize()) {
                    when (currentScreen) {
                        BottomNavItem.CHATS -> ChatsScreen(
                            navigationHandler = navigationHandler,
                            modalHazeState = modalHazeState,
                            bottomContentPadding = bottomBarHeight,
                            onModalStateChanged = { isActive ->
                                isModalActive = isActive
                            },
                            returnRow = { StandardReturnRow() },
                        )
                        BottomNavItem.WHISTLES -> WhistlesScreen(
                            navigationHandler = navigationHandler,
                            modalHazeState = modalHazeState,
                            bottomContentPadding = bottomBarHeight,
                            onModalStateChanged = { isActive ->
                                isModalActive = isActive
                            },
                        )
                        BottomNavItem.CALLS -> CallsScreen(
                            navigationHandler = navigationHandler,
                            onSelectingChanged = { callsSelecting = it },
                            modalHazeState = modalHazeState,
                            bottomContentPadding = bottomBarHeight,
                            onModalStateChanged = { isActive ->
                                isModalActive = isActive
                            },
                        )
                        BottomNavItem.SETTINGS -> SettingsScreen(
                            navigationHandler = navigationHandler,
                            modalHazeState = modalHazeState,
                            backupReminderRow = { BackupReminderRow() },
                            subscriptionSection = { SubscriptionSection(navigationHandler) },
                            diagnosticsRows = { DiagnosticsRows() },
                            bottomContentPadding = bottomBarHeight,
                            onModalStateChanged = { isActive ->
                                isModalActive = isActive
                            },
                        )
                    }
                }

                // Note: Global modals are now handled in Navigation.kt to ensure they appear on ALL screens
            }
        }
    }
}

private const val TAG = "MainScreen"

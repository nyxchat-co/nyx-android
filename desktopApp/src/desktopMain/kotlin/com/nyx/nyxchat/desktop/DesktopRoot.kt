package com.nyx.nyxchat.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.dialog
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import androidx.savedstate.read
import com.nyx.nyxchat.R
import com.nyx.nyxchat.desktop.call.CallOverlay
import com.nyx.nyxchat.desktop.di.ComponentViewModelFactory
import com.nyx.nyxchat.desktop.di.DesktopComponent
import com.nyx.nyxchat.desktop.files.ClipboardPaste
import com.nyx.nyxchat.desktop.files.ComposerInbox
import com.nyx.nyxchat.desktop.files.IncomingMedia
import com.nyx.nyxchat.desktop.shell.CALLS_PANE
import com.nyx.nyxchat.desktop.shell.LocalPaneAlone
import com.nyx.nyxchat.desktop.shell.MainWindow
import com.nyx.nyxchat.desktop.shell.ShellCommands
import com.nyx.nyxchat.desktop.shell.ShortcutCommand
import com.nyx.nyxchat.desktop.shell.TWO_PANE_MIN_WIDTH
import com.nyx.nyxchat.desktop.shell.chatId
import com.nyx.nyxchat.desktop.shell.closeCalls
import com.nyx.nyxchat.desktop.shell.closeSettings
import com.nyx.nyxchat.desktop.shell.entryOf
import com.nyx.nyxchat.desktop.shell.holds
import com.nyx.nyxchat.desktop.shell.isListRoute
import com.nyx.nyxchat.desktop.shell.onEscape
import com.nyx.nyxchat.desktop.shell.openInPane
import com.nyx.nyxchat.desktop.shell.openSettings
import com.nyx.nyxchat.desktop.shell.popInPane
import com.nyx.nyxchat.di.LocalAssistedFactories
import com.nyx.nyxchat.di.LocalViewModelFactory
import com.nyx.nyxchat.domain.onboarding.model.StartDestination
import com.nyx.nyxchat.resources.LocalResourceLocale
import com.nyx.nyxchat.resources.layoutDirectionOf
import com.nyx.nyxchat.ui.AppBanners
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.attachmentViewerDestination
import com.nyx.nyxchat.ui.backup.SupersededScreen
import com.nyx.nyxchat.ui.backup.SupersededViewModel
import com.nyx.nyxchat.ui.call.CallPlace
import com.nyx.nyxchat.ui.call.LocalCallDeviceSelector
import com.nyx.nyxchat.ui.call.LocalCallPlace
import com.nyx.nyxchat.ui.call.UnderCall
import com.nyx.nyxchat.ui.call.LocalScreenShare
import com.nyx.nyxchat.ui.chat.DroppedMedia
import com.nyx.nyxchat.ui.chat.LocalDragOver
import com.nyx.nyxchat.ui.chat.LocalDroppedMedia
import com.nyx.nyxchat.ui.chat.LocalMediaPaste
import com.nyx.nyxchat.ui.chat.ReceivedImage
import com.nyx.nyxchat.ui.chat.components.LocalAttachmentDragSource
import com.nyx.nyxchat.ui.chat.components.LocalPictures
import com.nyx.nyxchat.ui.chatDestination
import com.nyx.nyxchat.ui.components.GlassScene
import com.nyx.nyxchat.ui.conversationMediaDestination
import com.nyx.nyxchat.ui.devices.MainReplacedScreen
import com.nyx.nyxchat.ui.devices.MainReplacedViewModel
import com.nyx.nyxchat.ui.groupmembers.GroupMembersScreen
import com.nyx.nyxchat.ui.groupmembers.GroupMembersViewModel
import com.nyx.nyxchat.ui.hiddenChatsDestination
import com.nyx.nyxchat.ui.inapp.LocalInAppNotifier
import com.nyx.nyxchat.ui.inapp.NyxNotificationHost
import com.nyx.nyxchat.ui.inapp.rememberNoticeController
import com.nyx.nyxchat.ui.login.LockWindow
import com.nyx.nyxchat.ui.modal.GlobalModalsOver
import com.nyx.nyxchat.ui.navigation.NavigationEvent
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.navigation.LocalAppLocked
import com.nyx.nyxchat.ui.navigation.NavigationHandlerImpl
import com.nyx.nyxchat.ui.navigation.handleNavigationEvent
import com.nyx.nyxchat.ui.platform.BackHandlers
import com.nyx.nyxchat.ui.platform.LocalChatListSearches
import com.nyx.nyxchat.ui.platform.LocalChatSearches
import com.nyx.nyxchat.ui.platform.LocalVisibleChats
import com.nyx.nyxchat.ui.security.LocalScreenSecurity
import com.nyx.nyxchat.ui.setup.AppearanceWindow
import com.nyx.nyxchat.ui.setup.LinkWindow
import com.nyx.nyxchat.ui.setup.LocalSetupTopInset
import com.nyx.nyxchat.ui.setup.PinSetupWindow
import com.nyx.nyxchat.ui.setup.PrivacyLevelWindow
import com.nyx.nyxchat.ui.setup.WelcomeWindow
import com.nyx.nyxchat.ui.theme.LocalMessageTextSize
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.window.AboveModals
import com.nyx.nyxchat.ui.window.CallInfoPane
import com.nyx.nyxchat.ui.window.NothingOpen
import com.nyx.nyxchat.ui.window.WindowModals
import com.nyx.nyxchat.ui.window.WindowStrips
import com.nyx.nyxchat.ui.window.settings.SettingsBack
import com.nyx.nyxchat.ui.window.settings.SettingsFrontPage
import com.nyx.nyxchat.ui.window.settings.windowSettingsDestinations
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * @param topInset the room kept free at the top, for window buttons that lie over the content
 * @param onSetupShown told whether the open screen is a step of the setup, each time that changes
 */
@Composable
fun DesktopRoot(
    component: DesktopComponent,
    startRoute: String,
    topInset: Dp = 0.dp,
    onSetupShown: (Boolean) -> Unit = {},
) {
    val locale by component.languages.locale.collectAsState()
    val themeMode by component.observeThemeMode().collectAsState()
    val messageTextSize by component.observeMessageTextSize().collectAsState()
    val screenSecurity by component.observeScreenSecurity().collectAsState()
    val locked by component.authState.isLocked.collectAsState()
    val viewModelFactory = remember(component) { ComponentViewModelFactory(component.viewModelComponentFactory()) }
    val assistedFactories = remember(component) { component.viewModelComponentFactory().create(SavedStateHandle()).assistedFactories }
    val navigationHandler = component.navigationHandler
    val navController = rememberNavController()
    val paneNavigation = rememberNavController()
    val callPlace = remember { CallPlace() }
    PaneAwareNavigation(navigationHandler, navController, paneNavigation)
    val dropped = remember(component) { component.composerInbox.incoming().map { batch -> droppedOf(batch) } }
    val pasted = remember(component) { Modifier.pasteMedia(component.composerInbox) }
    CompositionLocalProvider(
        LocalViewModelFactory provides viewModelFactory,
        LocalAssistedFactories provides assistedFactories,
        LocalResourceLocale provides locale,
        LocalLayoutDirection provides layoutDirectionOf(locale),
        LocalPictures provides { model: Any -> component.pictures.load(model) },
        LocalDroppedMedia provides dropped,
        LocalDragOver provides component.composerInbox.dragOver,
        LocalMediaPaste provides pasted,
        LocalCallDeviceSelector provides component.callDevices,
        LocalCallPlace provides callPlace,
        LocalScreenShare provides component.screenShare,
        LocalChatListSearches provides component.shellCommands.chatListSearches,
        LocalChatSearches provides component.shellCommands.chatSearches,
        LocalVisibleChats provides component.chatOrder,
        LocalAttachmentDragSource provides component.attachmentDrag,
        LocalMessageTextSize provides messageTextSize,
        LocalScreenSecurity provides screenSecurity,
        LocalInAppNotifier provides component.inApp,
        LocalSetupTopInset provides topInset,
        LocalAppLocked provides locked,
    ) {
        MyApplicationTheme(themeMode = themeMode) {
            WindowModals {
                GlassScene {
                    val route by navController.currentBackStackEntryAsState()
                    val shownRoute = route?.destination?.route
                    val signedIn = shownRoute == Destinations.HOME
                    val inSetup = isSetupRoute(shownRoute ?: startRoute)
                    val setupShown by rememberUpdatedState(onSetupShown)
                    LaunchedEffect(inSetup) { setupShown(inSetup) }
                    val modals = component.globalModals
                    val windowStore = checkNotNull(LocalViewModelStoreOwner.current)
                    val keepReading = remember { mutableStateOf(false) }
                    val strips: @Composable () -> Unit = { Strips(component, windowStore, signedIn, keepReading) }
                    val superseded = hiltViewModel<SupersededViewModel>()
                    val isSuperseded by superseded.isSuperseded.collectAsState()
                    val mainReplaced = hiltViewModel<MainReplacedViewModel>()
                    val isReplaced by mainReplaced.isReplaced.collectAsState()
                    // The window buttons of macOS stay at the left, which in a language written from the right is nobody's start: a signed-in
                    // window then begins under them
                    val underButtons = signedIn && topInset > 0.dp && layoutDirectionOf(locale) == LayoutDirection.Rtl
                    Column(Modifier.fillMaxSize().background(NyxTheme.colors.background).padding(top = if (underButtons) MacTitleBarHeight else 0.dp)) {
                        // The main window draws the strips beside its rail; other screens, and a call that fills the window, have them on top
                        if (!signedIn || isSuperseded || isReplaced || callPlace.covers == UnderCall.WINDOW) {
                            Column(Modifier.insetTopWhenShown(topInset)) { WindowStrips(content = strips) }
                        }
                        Box(Modifier.weight(1f)) {
                            CallOverlay(component.calls, component.groupCalls) {
                                GlobalModalsOver(modals, signedIn) { modalHaze ->
                                    when {
                                        isSuperseded -> SupersededScreen(viewModel = superseded)
                                        isReplaced -> MainReplacedScreen(viewModel = mainReplaced)
                                        else -> NavHost(
                                            navController,
                                            startDestination = startRoute,
                                            modifier = pasted.then(modalHaze),
                                        ) {
                                            windowDestinations(navigationHandler) { Home(navigationHandler, component, paneNavigation, topInset, strips) }
                                        }
                                    }
                                }
                            }
                            PaywallNotice(component.paywallRequests)
                            VideoCodecNotice(component.video::recheck)
                            val notices = rememberNoticeController(component.authState.isLocked)
                            AboveModals { NyxNotificationHost(component.inApp, Modifier.align(Alignment.TopCenter), notices) }
                        }
                    }
                }
            }
        }
    }
}

/** The strips over the window. Their models are [store]'s, so each stays the one wherever the strips stand. */
@Composable
private fun Strips(component: DesktopComponent, store: ViewModelStoreOwner, signedIn: Boolean, keepReading: MutableState<Boolean>) {
    CompositionLocalProvider(LocalViewModelStoreOwner provides store) {
        AppBanners()
        if (signedIn) {
            val locale by component.languages.locale.collectAsState()
            val os = remember { System.getProperty("os.name") }
            SignedInBanners(component.observeUpdateRequired, component.desktopUpdates, locale, remember(os) { dateSettingsOpener(os) }, keepReading)
        }
    }
}

/**
 * The screens the right pane serves open there, on top of what is open, and Back returns to what is below; a chat replaces
 * what is open. Every other route goes through the window's own graph.
 */
@Composable
private fun PaneAwareNavigation(navigationHandler: NavigationHandlerImpl, navController: NavHostController, paneNavigation: NavHostController) {
    LaunchedEffect(navigationHandler, navController, paneNavigation) {
        navigationHandler.navigationEvents.collect { event ->
            val paneOpen = !isListRoute(paneNavigation.currentDestination?.route)
            when {
                event is NavigationEvent.Navigate && event.route.startsWith("${Destinations.CHAT}/") -> paneNavigation.openInPane(event.route)
                event is NavigationEvent.Navigate && paneNavigation.serves(event.route) -> paneNavigation.navigate(event.route, event.builder)
                event is NavigationEvent.PopUpTo && paneNavigation.serves(event.route) -> paneNavigation.popInPane(event.route, event.inclusive)
                paneOpen && event is NavigationEvent.NavigateUp -> paneNavigation.popBackStack()
                paneOpen && event is NavigationEvent.ReturnToChat -> paneNavigation.handleNavigationEvent(event)
                else -> navController.handleNavigationEventIfRouted(event)
            }
        }
    }
}

/** The screens of the window itself: the way in, and [home], the two-pane shell. */
internal fun NavGraphBuilder.windowDestinations(navigationHandler: NavigationHandler, home: @Composable () -> Unit) {
    composable(Destinations.WELCOME) { WelcomeWindow(navigationHandler) }
    composable(Destinations.LOGIN) { LockWindow(navigationHandler) }
    composable(Destinations.PIN_CODE_SET_UP) { PinSetupWindow(navigationHandler) }
    composable(Destinations.PRIVACY_LEVEL_SETUP) { PrivacyLevelWindow(navigationHandler) }
    composable(Destinations.APPEARANCE_SETUP) { AppearanceWindow(navigationHandler) }
    composable(Destinations.LINK_JOIN) { LinkWindow(navigationHandler) }
    composable(Destinations.HOME) { home() }
}

/** The screens of the right pane. */
internal fun NavGraphBuilder.paneDestinations(navigationHandler: NavigationHandler, paneNavigation: NavController) {
    chatDestination(navigationHandler)
    attachmentViewerDestination()
    hiddenChatsDestination(navigationHandler)
    conversationMediaDestination()
    // A panel over the chat, which stays on the screen behind it. Like pastPin, it draws nothing while the app is locked
    dialog(
        route = Destinations.GROUP_MEMBERS_ROUTE,
        arguments = listOf(navArgument(GroupMembersViewModel.ARG_GROUP_ID) { type = NavType.StringType }),
        dialogProperties = DialogProperties(usePlatformDefaultWidth = false, scrimColor = Color.Transparent),
    ) {
        if (!LocalAppLocked.current) GroupMembersScreen()
    }
    // A page opened outside the section, from a chat or a banner, has a model of its own
    windowSettingsDestinations(paneNavigation, navigationHandler, section = { paneNavigation.entryOf(SETTINGS_PANE) ?: it }) {
        when {
            // Opened from a chat or a banner, outside the section
            !paneNavigation.holds(SETTINGS_PANE) -> SettingsBack(stringResource(R.string.chat_back), navigationHandler::navigateUp)
            LocalPaneAlone.current -> SettingsBack(stringResource(R.string.settings_title), navigationHandler::navigateUp)
            else -> null
        }
    }
    composable(SETTINGS_PANE) {
        // Alone, the pane leaves the window to the list
        if (!LocalPaneAlone.current) SettingsFrontPage(navigationHandler)
    }
    composable(CALLS_PANE) { NothingOpen(hasChats = false, keys = emptyList()) }
    composable(Destinations.CALL_INFO_ROUTE) {
        CallInfoPane(
            viewModel = hiltViewModel(),
            log = hiltViewModel(),
            callViewModel = hiltViewModel(),
            onChat = { navigationHandler.navigate(Destinations.chatRoute(it)) },
            onGone = { paneNavigation.popBackStack(CALLS_PANE, inclusive = false) },
            onBack = if (LocalPaneAlone.current) navigationHandler::navigateUp else null,
        )
    }
}

private fun NavHostController.serves(route: String): Boolean = currentDestination != null && graph.findNode(route) != null

/** Routes the window has no screen for are dropped: the actions that lead to them are shared with the phone. */
internal fun NavController.handleNavigationEventIfRouted(event: NavigationEvent) {
    try {
        handleNavigationEvent(event)
    } catch (e: IllegalArgumentException) {
        Logger.d("DesktopRoot", "No screen for a ${event::class.simpleName} route")
    }
}

@Composable
private fun Home(
    navigationHandler: NavigationHandlerImpl,
    component: DesktopComponent,
    paneNavigation: NavHostController,
    topInset: Dp,
    strips: @Composable () -> Unit,
) {
    val commands = component.shellCommands
    val twoPanes by rememberUpdatedState(with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() } >= TWO_PANE_MIN_WIDTH)
    val unreadCount = remember(component) { component.observeUnreadCount().catch { emit(0) } }
    LaunchedEffect(component) {
        withContext(Dispatchers.IO) { component.runMessageExpiry() }
    }
    LaunchedEffect(commands, paneNavigation) {
        commands.shortcuts.collect { command ->
            when (command) {
                // The main window's own
                ShortcutCommand.QuickSwitcher -> Unit
                ShortcutCommand.SearchMessages -> {
                    // The search is the chat list's
                    paneNavigation.closeCalls()
                    paneNavigation.closeSettings()
                    commands.searchMessages(twoPanes, paneNavigation.currentDestination?.route)
                }
                ShortcutCommand.SearchInChat -> commands.chatSearches.tryEmit(Unit)
                ShortcutCommand.Settings -> paneNavigation.openSettings()
                ShortcutCommand.LockNow -> {
                    component.callHangup.endAll()
                    component.sessionLock.lockNow()
                }
                ShortcutCommand.PreviousChat -> component.chatOrder.step(paneNavigation.openChatId(), -1)
                ShortcutCommand.NextChat -> component.chatOrder.step(paneNavigation.openChatId(), 1)
                is ShortcutCommand.JumpToChat -> component.chatOrder.jump(command.position)
            }
        }
    }
    // Written from the right, the rail stands away from the window buttons and the whole window starts under them
    val railUnderButtons = topInset > 0.dp && LocalLayoutDirection.current == LayoutDirection.Ltr
    val callPlace = LocalCallPlace.current
    Box(
        Modifier.onEscape {
            val paneOpen = !isListRoute(paneNavigation.currentDestination?.route)
            when {
                BackHandlers.dispatch() -> true
                paneOpen -> {
                    navigationHandler.navigateUp()
                    true
                }
                else -> false
            }
        },
    ) {
        MainWindow(
            navigationHandler,
            commands,
            unreadCount,
            paneNavigation,
            topInset = if (railUnderButtons) RailTopInset else 0.dp,
            banners = { if (callPlace.covers != UnderCall.WINDOW) strips() },
        )
    }
}

/** Opens the chat list's search of messages, bringing the list back first when the open screen covers it, as the viewer always does. */
internal fun ShellCommands.searchMessages(twoPanes: Boolean, paneRoute: String?) {
    if (!twoPanes || paneRoute == Destinations.ATTACHMENT_VIEWER_ROUTE) requestList()
    requestChatListSearch()
}

private fun NavHostController.openChatId(): String? = currentBackStackEntry?.chatId()

/** The room above the first button of the rail for window buttons that lie over it. */
private val RailTopInset = 40.dp

/** The right pane's route for Settings, the one screen of it that has no route on the phone: there it is a tab. */
internal const val SETTINGS_PANE = "settings"

private fun droppedOf(batch: List<IncomingMedia>) = DroppedMedia(
    files = batch.filterIsInstance<IncomingMedia.FromFile>().map { it.file.toURI().toString() },
    images = batch.filterIsInstance<IncomingMedia.FromImage>().map { ReceivedImage(it.png, "image/png") },
)

/** Ctrl+V on Windows and Linux, Cmd+V on macOS, never with Alt: AltGr+V types a character on some layouts. */
internal fun KeyEvent.isPasteShortcut(mac: Boolean): Boolean =
    type == KeyEventType.KeyDown && key == Key.V && !isAltPressed && (if (mac) isMetaPressed else isCtrlPressed)

/** Files or a picture on the clipboard go to the open chat's composer, and any other paste is left to the text field. */
private fun Modifier.pasteMedia(inbox: ComposerInbox): Modifier = onPreviewKeyEvent { event ->
    if (!event.isPasteShortcut(System.getProperty("os.name").startsWith("Mac"))) return@onPreviewKeyEvent false
    val media = ClipboardPaste().read()
    inbox.offer(media)
    media.isNotEmpty()
}

/** The route the app opens on, and whether the setup finished here, which the connection waits on; the same answer the phone's start gives. */
suspend fun DesktopComponent.openingRoute(): String {
    val result = startDestination()
    if (!result.checkFailed || result.destination == StartDestination.LOGIN) {
        authState.setSetupCompletedState(result.destination == StartDestination.LOGIN)
    }
    return when (result.destination) {
        StartDestination.LOGIN -> Destinations.LOGIN
        StartDestination.WELCOME, StartDestination.CLEAR_APP_DATA -> Destinations.WELCOME
    }
}

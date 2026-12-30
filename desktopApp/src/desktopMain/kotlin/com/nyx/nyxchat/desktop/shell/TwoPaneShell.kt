package com.nyx.nyxchat.desktop.shell

import androidx.compose.animation.ExitTransition
import androidx.compose.animation.EnterTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.nyx.nyxchat.desktop.SETTINGS_PANE
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.components.BottomNavItem
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.window.settings.SettingsTopic
import java.awt.Cursor
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/** The right pane's route while nothing is open: in the single-pane layout the list then takes the window. */
const val PANE_EMPTY = "pane_empty"

/** The right pane's route of the Calls section with no contact chosen. It lies over what was open, which stays below. */
const val CALLS_PANE = "calls_pane"

/** Whether the right pane's [route] has nothing to show by itself: a narrow window then shows the list. */
fun isListRoute(route: String?): Boolean = route == null || route == PANE_EMPTY || route == CALLS_PANE || route == SETTINGS_PANE

/** Whether the window is too narrow for two panes, so the open screen fills it and needs its own way back to the list. */
val LocalPaneAlone = compositionLocalOf { false }

/** The window width from which the list and the open screen sit side by side. */
val TWO_PANE_MIN_WIDTH = 820.dp

val LIST_MIN_WIDTH = 320.dp
val LIST_MAX_WIDTH = 380.dp

private val DIVIDER_GRAB_WIDTH = Dimensions.spacingSmall
private const val DIVIDER_ALPHA = 0.1f

/** Shows [route] in the right pane in place of what is open there. One that is open below something else keeps what it holds. */
fun NavHostController.openInPane(route: String) {
    val open = holds(route)
    if (open) popBackStack(route, inclusive = false)
    // One that is on top already is named again, which is how a call over it learns to step aside
    navigate(route) {
        if (!open) popUpTo(PANE_EMPTY)
        launchSingleTop = true
    }
}

/** The entry of [route] in the right pane, on top or below what was opened over it, or null when it is not there. */
fun NavController.entryOf(route: String): NavBackStackEntry? = try {
    getBackStackEntry(route)
} catch (_: IllegalArgumentException) {
    null
}

/** Whether [route] is in the right pane, as [entryOf] finds it. */
fun NavController.holds(route: String): Boolean = entryOf(route) != null

/** Shows the Calls section over the chat that is open, which the way back to Chats shows again. */
fun NavHostController.openCalls() {
    closeSettings()
    layOver(CALLS_PANE)
}

/** Shows the calls of one contact in place of the page of another. */
fun NavHostController.openCallsOf(conversationId: String) {
    if (currentBackStackEntry?.callContactId() == conversationId) return
    navigate(Destinations.callInfoRoute(conversationId)) { popUpTo(CALLS_PANE) }
}

/** Leaves the Calls section for what was open before it. */
fun NavHostController.closeCalls() {
    popBackStack(CALLS_PANE, inclusive = true)
}

/** Shows the Settings section over the chat that is open, as [openCalls] does. */
fun NavHostController.openSettings() {
    closeCalls()
    layOver(SETTINGS_PANE)
}

/** Lays [section] over what is open. The viewer ends a view-once look and its player only as it closes, so it does not stay below. */
private fun NavHostController.layOver(section: String) {
    if (!holds(section)) navigate(section) { popUpTo(Destinations.ATTACHMENT_VIEWER_ROUTE) { inclusive = true } }
}

/** Shows one page of Settings in place of another. */
fun NavHostController.openSettingsPage(route: String) {
    navigate(route) {
        popUpTo(SETTINGS_PANE)
        launchSingleTop = true
    }
}

/** Leaves the Settings section for what was open before it. */
fun NavHostController.closeSettings() {
    popBackStack(SETTINGS_PANE, inclusive = true)
}

/** Goes back to [route]. A section that lies over it stays: a chat that is deleted below asks for this too. */
fun NavHostController.popInPane(route: String, inclusive: Boolean) {
    val section = section()
    val contact = currentBackStackEntry?.callContactId()
    val page = SettingsTopic.of(currentDestination?.route)
    popBackStack(route, inclusive)
    if (section == section()) return
    openSection(section)
    contact?.let(::openCallsOf)
    page?.let { openSettingsPage(it.route) }
}

/** The section of the rail that the right pane belongs to. */
fun NavHostController.section(): BottomNavItem = when {
    holds(SETTINGS_PANE) -> BottomNavItem.SETTINGS
    holds(CALLS_PANE) -> BottomNavItem.CALLS
    else -> BottomNavItem.CHATS
}

/** Shows the section [item] of the rail. */
fun NavHostController.openSection(item: BottomNavItem) {
    when (item) {
        BottomNavItem.SETTINGS -> openSettings()
        BottomNavItem.CALLS -> openCalls()
        else -> {
            closeSettings()
            closeCalls()
            // A page of Settings that a chat or a banner opened has no section to close
            while (SettingsTopic.of(currentDestination?.route) != null && popBackStack()) Unit
        }
    }
}

/**
 * The desktop window: the [rail], then [list] with a draggable divider, the open screen on the right in its own `NavHost`. Below
 * [TWO_PANE_MIN_WIDTH] one of them fills the window: the list while the pane is empty, the open screen otherwise; back
 * returns to the list. The rail goes with the list. A value from [showList] empties the pane, which then shows [nothingOpen].
 * The viewer covers the whole window at any width. [paneFrame] stands around the open screen and is told whether that screen
 * fills the window. [banners] stand over the list and the open screen, beside the rail.
 */
@Composable
fun TwoPaneShell(
    list: @Composable (open: (String) -> Unit) -> Unit,
    pane: NavGraphBuilder.() -> Unit,
    modifier: Modifier = Modifier,
    paneNavigation: NavHostController = rememberNavController(),
    showList: Flow<Unit> = emptyFlow(),
    rail: @Composable () -> Unit = {},
    nothingOpen: @Composable () -> Unit = {},
    paneFrame: @Composable (alone: Boolean, content: @Composable () -> Unit) -> Unit = { _, content -> content() },
    banners: @Composable () -> Unit = {},
) {
    val route = paneNavigation.currentBackStackEntryAsState().value?.destination?.route
    val listOnly = isListRoute(route)
    val covered = route == Destinations.ATTACHMENT_VIEWER_ROUTE
    LaunchedEffect(showList) {
        showList.collect { paneNavigation.popBackStack(PANE_EMPTY, inclusive = false) }
    }
    BoxWithConstraints(modifier.fillMaxSize()) {
        val twoPanes = maxWidth >= TWO_PANE_MIN_WIDTH && !covered
        var listWidth by remember { mutableStateOf(LIST_MIN_WIDTH) }
        val density = LocalDensity.current
        CompositionLocalProvider(LocalPaneAlone provides !twoPanes) {
            Row(Modifier.fillMaxSize()) {
                if (twoPanes || listOnly) rail()
                Column(Modifier.weight(1f)) {
                    if (!covered) banners()
                    Row(Modifier.weight(1f)) {
                        if (twoPanes || listOnly) {
                            Box(if (twoPanes) Modifier.width(listWidth).fillMaxHeight() else Modifier.weight(1f).fillMaxHeight()) {
                                list { paneNavigation.openInPane(it) }
                            }
                        }
                        if (twoPanes) {
                            PaneDivider(onDrag = { delta ->
                                listWidth = (listWidth + with(density) { delta.toDp() }).coerceIn(LIST_MIN_WIDTH, LIST_MAX_WIDTH)
                            })
                        }
                        Box(if (twoPanes || !listOnly) Modifier.weight(1f).fillMaxHeight() else Modifier.width(0.dp)) {
                            paneFrame(!twoPanes) {
                                // At once, as a screen that fades out still takes clicks and Escape, and answers a second time
                                NavHost(
                                    paneNavigation,
                                    startDestination = PANE_EMPTY,
                                    enterTransition = { EnterTransition.None },
                                    exitTransition = { ExitTransition.None },
                                ) {
                                    composable(PANE_EMPTY) { nothingOpen() }
                                    pane()
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PaneDivider(onDrag: (Float) -> Unit) {
    // The list is on the other side in a language written from the right, so the drag counts the other way
    val mirrored = LocalLayoutDirection.current == LayoutDirection.Rtl
    // The line takes one dp of the window; what is dragged reaches over both of its sides
    Box(
        Modifier
            .zIndex(1f)
            .width(Dimensions.borderWidthThin)
            .fillMaxHeight()
            .background(NyxTheme.colors.content.copy(alpha = DIVIDER_ALPHA)),
    ) {
        Box(
            Modifier
                .align(Alignment.Center)
                .requiredWidth(DIVIDER_GRAB_WIDTH)
                .fillMaxHeight()
                .pointerHoverIcon(PointerIcon(Cursor(Cursor.E_RESIZE_CURSOR)))
                .draggable(rememberDraggableState(onDrag), Orientation.Horizontal, reverseDirection = mirrored),
        )
    }
}

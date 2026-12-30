package com.nyx.nyxchat.desktop

import androidx.compose.material3.Text
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.runComposeUiTest
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.nyx.nyxchat.desktop.ports.LinkedDesktopCapabilities
import com.nyx.nyxchat.desktop.shell.PANE_EMPTY
import com.nyx.nyxchat.domain.devices.PlatformCapabilities
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import org.mockito.kotlin.mock
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class SharedActionsTest {
    private val capabilities = LinkedDesktopCapabilities()

    /** The routes the shared screens open that the desktop leaves out, each with the capability that takes the entry to it away. */
    private val hidden: Map<String, (PlatformCapabilities) -> Boolean> = mapOf(
        "NEW_CONTACT" to { it.canAddContacts },
        "ORG_DIRECTORY" to { it.canStartWhistles },
        "BACKUP_CREATE" to { it.canExportAccount },
        "TRANSFER_SEND" to { it.canExportAccount },
        "DELETE_ACCOUNT" to { it.canDeleteAccount },
        "PRESENCE_CHECK" to { it.canCheckPresence },
        "STORAGE" to { it.canManageStorage },
    )

    /** The routes the desktop shows in a place of its own in place of a screen: the archive takes the chat list's. */
    private val inPlace = setOf("archivedChatsRoute")

    private val routeBuilders: Map<String, String> = mapOf(
        "chatRoute" to Destinations.chatRoute("c1"),
        "chatRouteWithMessage" to Destinations.chatRouteWithMessage("c1", "m1"),
        "archivedChatsRoute" to Destinations.archivedChatsRoute(whistles = false),
        "attachmentViewerRoute" to Destinations.attachmentViewerRoute("c1", "a1", fromChat = true),
        "groupMembersRoute" to Destinations.groupMembersRoute("g1"),
        "conversationMediaRoute" to Destinations.conversationMediaRoute("c1"),
    )

    @Test
    fun `every route a shared screen opens is served by the window or the pane, or its entry is hidden, and never both`() = runComposeUiTest {
        lateinit var window: NavHostController
        lateinit var pane: NavHostController
        setContent {
            val navigation = mock<NavigationHandler>()
            window = rememberNavController()
            pane = rememberNavController()
            NavHost(window, startDestination = Destinations.HOME) { windowDestinations(navigation) { Text("home") } }
            NavHost(pane, startDestination = PANE_EMPTY) {
                composable(PANE_EMPTY) {}
                paneDestinations(navigation, pane)
            }
        }
        waitForIdle()

        val opened = routesOpenedBySharedScreens()
        assertTrue(opened.isNotEmpty())
        val served = opened.filterValues { route -> window.graph.findNode(route) != null || pane.graph.findNode(route) != null }.keys
        val offered = opened.keys.filter { it !in served && it !in inPlace && hidden[it]?.invoke(capabilities) != false }
        assertEquals(emptyList(), offered, "routes that are neither served nor hidden")
        assertEquals(emptySet(), served.intersect(hidden.keys), "routes that are served and also named as hidden")
    }

    /** The symbol and the route of every [Destinations] member that a navigation call of the shared sources names. */
    private fun routesOpenedBySharedScreens(): Map<String, String> {
        val call = Regex("""(?:navigate|navigateAndClearStack|returnToChat|popUpTo)\(\s*Destinations\.(\w+)""")
        return File("../app/src/jvmShared/kotlin").walkTopDown()
            .filter { it.extension == "kt" }
            .flatMap { call.findAll(it.readText()).map { match -> match.groupValues[1] } }
            .distinct()
            .associateWith(::destination)
    }

    private fun destination(symbol: String): String =
        routeBuilders[symbol] ?: Destinations::class.java.getField(symbol).get(null) as String
}

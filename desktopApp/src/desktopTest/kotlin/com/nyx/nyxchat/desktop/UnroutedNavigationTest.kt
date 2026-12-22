package com.nyx.nyxchat.desktop

import androidx.compose.material3.Text
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.runComposeUiTest
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.navigation.NavigationEvent
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class UnroutedNavigationTest {
    private val unrouted = listOf(
        NavigationEvent.Navigate("storage"),
        NavigationEvent.Navigate("paywall/GROUP"),
        NavigationEvent.Navigate("org_directory"),
        NavigationEvent.NavigateAndClearStack("backup_create"),
        NavigationEvent.ReturnToChat("conversation_settings/c1", leaving = "none"),
    )

    @Test
    fun `a route the window has no screen for is dropped and the screen stays`() = runComposeUiTest {
        lateinit var navController: NavHostController
        setContent {
            navController = rememberNavController()
            NavHost(navController, startDestination = Destinations.HOME) { composable(Destinations.HOME) { Text("home") } }
        }
        waitForIdle()

        unrouted.forEach { navController.handleNavigationEventIfRouted(it) }

        assertEquals(Destinations.HOME, navController.currentDestination?.route)
    }
}

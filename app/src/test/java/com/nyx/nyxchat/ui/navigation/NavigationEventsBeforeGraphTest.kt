package com.nyx.nyxchat.ui.navigation

import android.app.Application
import androidx.navigation.NavHostController
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.compose.composable
import androidx.navigation.createGraph
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.Destinations
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * How a started activity applies the navigation events. A login queued while no activity existed
 * must not be taken before the NavHost has set the graph: `popUpTo(graph.id)` throws on a controller
 * that has none, which was a crash at launch. And no activity shows a screen past the PIN while the
 * app is locked, whichever of them took the lock's login screen.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class NavigationEventsBeforeGraphTest {

    private val context: Application = RuntimeEnvironment.getApplication()

    @Test
    fun `should hold a queued event until the graph is set, then apply it`() = runTest {
        // Given - a controller with no graph yet, and a login already queued
        val navController = NavHostController(context).apply { navigatorProvider.addNavigator(ComposeNavigator()) }
        val handler = NavigationHandlerImpl()
        handler.navigateAndClearStack(Destinations.LOGIN)

        // When - the effect starts before the NavHost exists
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { navController.applyNavigationEvents(handler.navigationEvents) { false } }

        // Then - nothing was taken, and nothing threw
        assertEquals(null, navController.currentBackStackEntry)

        // When - the NavHost sets its graph
        navController.graph = navController.createGraph(startDestination = Destinations.WELCOME) {
            composable(Destinations.WELCOME) { }
            composable(Destinations.LOGIN) { }
        }
        testScheduler.advanceUntilIdle()

        // Then
        assertEquals(Destinations.LOGIN, navController.currentDestination?.route)
        job.cancel()
    }

    @Test
    fun `should show the login screen in an activity started after another took the lock's login screen`() = runTest {
        // Given - two activities past the PIN on a chat, both stopped, and a lock in the background
        val hub = NavigationHandlerImpl()
        val first = signedInController()
        val second = signedInController()
        hub.navigateAndClearStack(Destinations.LOGIN)

        // When - one comes back from the launcher and takes the waiting login screen, the other later from the recents
        start(first, hub.scoped()) { true }
        start(second, hub.scoped()) { true }

        // Then
        assertEquals(listOf(Destinations.LOGIN), first.screenRoutes)
        assertEquals(listOf(Destinations.LOGIN), second.screenRoutes)
    }

    @Test
    fun `should open nothing past the PIN over the login screen while locked`() = runTest {
        // Given - locked, on the login screen
        val handler = NavigationHandlerImpl().scoped()
        val navController = testNavController(context, Destinations.LOGIN)
        start(navController, handler) { true }

        // When - a chat queued before the lock, as a send that finished late opens it
        handler.navigate(Destinations.chatRoute("c1"))
        handler.returnToChat(Destinations.chatRoute("c1"), Destinations.NEW_CONTACT)
        handler.navigateAndClearStack(Destinations.HOME)

        // Then
        assertEquals(listOf(Destinations.LOGIN), navController.screenRoutes)
    }

    private fun signedInController() = testNavController(context, Destinations.LOGIN).apply {
        navigate(Destinations.HOME) { popUpTo(Destinations.LOGIN) { inclusive = true } }
        navigate(Destinations.chatRoute("c1"))
        assertEquals(listOf(Destinations.HOME, Destinations.CHAT_ROUTE_WITH_MESSAGE), screenRoutes)
    }

    private fun TestScope.start(navController: NavHostController, handler: NavigationHandler, isBehindPin: () -> Boolean) {
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { navController.applyNavigationEvents(handler.navigationEvents, isBehindPin) }
    }
}

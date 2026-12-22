package com.nyx.nyxchat.ui.notification

import android.app.Application
import android.content.Intent
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.components.BottomNavItem
import com.nyx.nyxchat.ui.navigation.NavigationHandlerImpl
import com.nyx.nyxchat.ui.navigation.handleNavigationEvent
import com.nyx.nyxchat.ui.navigation.screenRoutes
import com.nyx.nyxchat.ui.navigation.testNavController
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Pins what a notification tap does to the real back stack around the app lock
 * (`docs/protocols/push.md`, decision 3: the app stays generic until the PIN).
 *
 * The events go through [NavigationHandlerImpl] and [handleNavigationEvent] as in the app, in the
 * order they are queued. The lock is the navigation `AppLockObserver.lock` queues; the tap is
 * `MainActivity.onNewIntent` handing its intent to [NotificationRouteHandler]. Either may come
 * first, and the login screen is on top at the end either way, with nothing of the signed-in app
 * under it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class NotificationTapNavigationTest {

    private val context: Application = RuntimeEnvironment.getApplication()
    private val intents = NotificationIntents(context)
    private val navigationHandler = NavigationHandlerImpl()
    private val routeHandler = NotificationRouteHandler(intents, navigationHandler, PendingChatRequestStore())
    private val navController = testNavController(context, Destinations.LOGIN)

    @Test
    fun `should keep the login screen when a tap follows the lock`() = runTest {
        // Given - signed in, on a conversation, with a notification posted while in the background
        applyNavigationEvents()
        signInAndOpenConversation()
        val tap = tap()

        // When - the return to the foreground locks, and the tap is handed over after that
        lock()
        routeHandler.handle(tap)

        // Then
        assertLocked()
    }

    @Test
    fun `should keep the login screen when the lock follows a tap`() = runTest {
        // Given
        applyNavigationEvents()
        signInAndOpenConversation()
        val tap = tap()

        // When
        routeHandler.handle(tap)
        lock()

        // Then
        assertLocked()
    }

    @Test
    fun `should bring the chat list forward for a tap while the app is unlocked`() = runTest {
        // Given
        applyNavigationEvents()
        signInAndOpenConversation()

        // When
        routeHandler.handle(tap())

        // Then
        assertEquals(listOf(Destinations.HOME), navController.screenRoutes)
        assertEquals(BottomNavItem.CHATS, withTimeoutOrNull(1_000) { routeHandler.tabRequests.first() })
    }

    @Test
    fun `should bring the Whistles tab forward for a whistle tap while the app is unlocked`() = runTest {
        // Given
        applyNavigationEvents()
        signInAndOpenConversation()

        // When
        routeHandler.handle(tap(NotificationRoute.WHISTLES))

        // Then
        assertEquals(listOf(Destinations.HOME), navController.screenRoutes)
        assertEquals(BottomNavItem.WHISTLES, withTimeoutOrNull(1_000) { routeHandler.tabRequests.first() })
    }

    @Test
    fun `should keep the login screen when a whistle tap follows the lock`() = runTest {
        // Given
        applyNavigationEvents()
        signInAndOpenConversation()
        val tap = tap(NotificationRoute.WHISTLES)

        // When
        lock()
        routeHandler.handle(tap)

        // Then
        assertLocked()
    }

    /** Applies each queued event at once, the way `NavigationEventEffect` does on the main thread. */
    private fun TestScope.applyNavigationEvents() {
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            navigationHandler.navigationEvents.collect { navController.handleNavigationEvent(it) }
        }
    }

    private fun signInAndOpenConversation() {
        navigationHandler.navigateAndClearStack(Destinations.HOME)
        navigationHandler.navigate(Destinations.chatRoute("c1"))
        assertEquals(listOf(Destinations.HOME, Destinations.CHAT_ROUTE_WITH_MESSAGE), navController.screenRoutes)
    }

    /** What `AppLockObserver.lock` navigates. */
    private fun lock() {
        navigationHandler.navigateAndClearStack(Destinations.LOGIN)
    }

    private fun tap(route: NotificationRoute = NotificationRoute.CHAT_LIST): Intent = Intent(shadowOf(intents.forRoute(route)).savedIntent)

    private fun assertLocked() {
        assertEquals(Destinations.LOGIN, navController.currentDestination?.route)
        assertEquals(listOf(Destinations.LOGIN), navController.screenRoutes)
    }
}

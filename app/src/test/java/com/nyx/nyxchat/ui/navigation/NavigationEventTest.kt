package com.nyx.nyxchat.ui.navigation

import android.app.Application
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.Destinations
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Pins what [handleNavigationEvent] does to a real back stack around the PIN.
 *
 * Login and the end of setup clear the stack to HOME, which takes the graph's start destination
 * (LOGIN or WELCOME) off it. The app lock then clears it to the login screen
 * (`AppLockObserver.lock`), and nothing of the signed-in app may stay under it: not for system Back,
 * and not for a pop such as a notification tap's. A pop that would take the login screen or welcome
 * off the stack is ignored, whatever else is on it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class NavigationEventTest {

    private val context: Application = RuntimeEnvironment.getApplication()

    @Test
    fun `should leave only the login screen when the app locks after a login`() {
        // Given - a set-up install opens on the PIN, and the user goes from the chat list into a conversation
        val navController = testNavController(context, Destinations.LOGIN)
        navController.handleNavigationEvent(NavigationEvent.NavigateAndClearStack(Destinations.HOME))
        navController.handleNavigationEvent(NavigationEvent.Navigate(Destinations.chatRoute("c1")))

        // When - the app lock
        navController.handleNavigationEvent(NavigationEvent.NavigateAndClearStack(Destinations.LOGIN))

        // Then
        assertEquals(listOf(Destinations.LOGIN), navController.screenRoutes)
    }

    @Test
    fun `should leave only the login screen when the app locks after setup`() {
        // Given - a fresh install goes through setup and About You clears the stack to HOME
        val navController = testNavController(context, Destinations.WELCOME)
        listOf(Destinations.PIN_CODE_SET_UP, Destinations.APPEARANCE_SETUP, Destinations.BIOMETRICS, Destinations.ABOUT_YOU)
            .forEach { navController.handleNavigationEvent(NavigationEvent.Navigate(it)) }
        navController.handleNavigationEvent(NavigationEvent.NavigateAndClearStack(Destinations.HOME))

        // When - the app lock
        navController.handleNavigationEvent(NavigationEvent.NavigateAndClearStack(Destinations.LOGIN))

        // Then
        assertEquals(listOf(Destinations.LOGIN), navController.screenRoutes)
    }

    @Test
    fun `should give system Back nothing to return to on the login screen after the lock`() {
        // Given
        val navController = testNavController(context, Destinations.LOGIN)
        navController.handleNavigationEvent(NavigationEvent.NavigateAndClearStack(Destinations.HOME))

        // When - the app lock
        navController.handleNavigationEvent(NavigationEvent.NavigateAndClearStack(Destinations.LOGIN))

        // Then - the NavHost's Back handler stays off, and Back leaves the app instead of showing HOME
        assertEquals(listOf(Destinations.LOGIN), navController.screenRoutes)
        assertNull(navController.previousBackStackEntry)
    }

    @Test
    fun `should clear the stack to HOME at login as before`() {
        // Given
        val navController = testNavController(context, Destinations.LOGIN)

        // When - the PIN is accepted
        navController.handleNavigationEvent(NavigationEvent.NavigateAndClearStack(Destinations.HOME))

        // Then
        assertEquals(listOf(Destinations.HOME), navController.screenRoutes)
    }

    @Test
    fun `should not pop the login screen to reach a screen under it`() {
        // Given - HOME under the login screen, as a lock that did not clear the stack leaves it
        val navController = testNavController(context, Destinations.LOGIN)
        navController.handleNavigationEvent(NavigationEvent.NavigateAndClearStack(Destinations.HOME))
        navController.handleNavigationEvent(NavigationEvent.Navigate(Destinations.LOGIN))

        // When
        navController.handleNavigationEvent(NavigationEvent.PopUpTo(Destinations.HOME))

        // Then
        assertEquals(Destinations.LOGIN, navController.currentDestination?.route)
        assertEquals(listOf(Destinations.HOME, Destinations.LOGIN), navController.screenRoutes)
    }

    @Test
    fun `should not pop welcome off the stack`() {
        // Given
        val navController = testNavController(context, Destinations.WELCOME)
        navController.handleNavigationEvent(NavigationEvent.Navigate(Destinations.PIN_CODE_SET_UP))

        // When
        navController.handleNavigationEvent(NavigationEvent.PopUpTo(Destinations.WELCOME, inclusive = true))

        // Then
        assertEquals(listOf(Destinations.WELCOME, Destinations.PIN_CODE_SET_UP), navController.screenRoutes)
    }

    @Test
    fun `should still pop back to HOME from a signed-in screen`() {
        // Given
        val navController = testNavController(context, Destinations.LOGIN)
        navController.handleNavigationEvent(NavigationEvent.NavigateAndClearStack(Destinations.HOME))
        navController.handleNavigationEvent(NavigationEvent.Navigate(Destinations.chatRoute("c1")))

        // When
        navController.handleNavigationEvent(NavigationEvent.PopUpTo(Destinations.HOME))

        // Then
        assertEquals(listOf(Destinations.HOME), navController.screenRoutes)
    }
}

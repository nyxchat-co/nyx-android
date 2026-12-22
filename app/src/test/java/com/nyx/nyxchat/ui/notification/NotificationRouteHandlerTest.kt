package com.nyx.nyxchat.ui.notification

import android.app.Application
import android.content.Intent
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.MainActivity
import com.nyx.nyxchat.ui.components.BottomNavItem
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Pins what `MainActivity` does with a notification tap (`docs/protocols/push.md`, "What a woken app does"). A tap
 * with this process's token brings forward the list that shows what it announced: the Chats tab for
 * a chat message or a connection, the Whistles tab for a whistle message. Any other intent leaves
 * navigation alone.
 *
 * The list is reached only by popping back to HOME, never by navigating to it. What that pop does
 * to a real back stack around the app lock, in either order, is pinned by
 * `NotificationTapNavigationTest`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class NotificationRouteHandlerTest {

    private val context: Application = RuntimeEnvironment.getApplication()
    private val intents = NotificationIntents(context)
    private val navigationHandler: NavigationHandler = mock()
    private val chatRequests = PendingChatRequestStore()
    private val handler = NotificationRouteHandler(intents, navigationHandler, chatRequests)

    @Test
    fun `should bring the chat list forward for a tap on a chat notification`() = runTest {
        // Given
        val tap = tap(NotificationRoute.CHAT_LIST)

        // When
        val handled = handler.handle(tap)

        // Then
        assertTrue(handled)
        verify(navigationHandler).popUpTo(Destinations.HOME, false)
        assertEquals(BottomNavItem.CHATS, withTimeoutOrNull(1_000) { handler.tabRequests.first() })
    }

    @Test
    fun `should bring the Whistles tab forward for a tap on a whistle notification`() = runTest {
        // Given
        val tap = tap(NotificationRoute.WHISTLES)

        // When
        val handled = handler.handle(tap)

        // Then
        assertTrue(handled)
        verify(navigationHandler).popUpTo(Destinations.HOME, false)
        assertEquals(BottomNavItem.WHISTLES, withTimeoutOrNull(1_000) { handler.tabRequests.first() })
    }

    @Test
    fun `should park the chat of a tap that names one, and the chats tab with it`() = runTest {
        // When
        val handled = handler.handle(Intent(shadowOf(intents.forChat("chat-1")).savedIntent))

        // Then - the main screen opens it past the PIN
        assertTrue(handled)
        assertEquals(BottomNavItem.CHATS, withTimeoutOrNull(1_000) { handler.tabRequests.first() })
        assertEquals("chat-1", chatRequests.claim())
    }

    @Test
    fun `should park no chat for a tap on the list, or for a chat id without the token`() {
        // When
        handler.handle(tap(NotificationRoute.CHAT_LIST))
        val forged = Intent(shadowOf(intents.forChat("chat-1")).savedIntent).putExtra(NotificationIntents.EXTRA_TOKEN, "forged")
        handler.handle(forged)

        // Then
        assertNull(chatRequests.claim())
    }

    @Test
    fun `should ask for the tab of the latest tap only`() = runTest {
        // Given - a chat tap and then a whistle tap, both before the main screen collects, as while locked
        handler.handle(tap(NotificationRoute.CHAT_LIST))
        handler.handle(tap(NotificationRoute.WHISTLES))

        // When
        val requests = mutableListOf<BottomNavItem>()
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { handler.tabRequests.toList(requests) }

        // Then
        assertEquals(listOf(BottomNavItem.WHISTLES), requests)
        collector.cancel()
    }

    @Test
    fun `should ask for the tab of the tap that created the activity without popping`() = runTest {
        // Given - the process lived on without an activity, and a whistle notification starts one
        val tap = tap(NotificationRoute.WHISTLES)

        // When
        val handled = handler.handleStartingIntent(tap)

        // Then - no back stack to pop yet; the tab waits for the main screen past the PIN
        assertTrue(handled)
        verifyNoInteractions(navigationHandler)
        assertEquals(BottomNavItem.WHISTLES, withTimeoutOrNull(1_000) { handler.tabRequests.first() })
    }

    @Test
    fun `should never navigate to the signed-in screens itself`() {
        // When
        NotificationRoute.entries.forEach { handler.handle(tap(it)) }

        // Then
        verify(navigationHandler, never()).navigate(any(), any())
        verify(navigationHandler, never()).navigateAndClearStack(any())
    }

    @Test
    fun `should leave navigation alone for forged routing extras`() = runTest {
        // Given
        intents.forRoute(NotificationRoute.WHISTLES)
        val forged = Intent(context, MainActivity::class.java)
            .putExtra(NotificationIntents.EXTRA_ROUTE, "whistles")
            .putExtra(NotificationIntents.EXTRA_TOKEN, "guessed-token")

        // When
        val handled = handler.handle(forged)
        val handledAtStart = handler.handleStartingIntent(forged)

        // Then
        assertFalse(handled)
        assertFalse(handledAtStart)
        verifyNoInteractions(navigationHandler)
        assertNull(withTimeoutOrNull(100) { handler.tabRequests.first() })
    }

    @Test
    fun `should leave navigation alone for a tap on a notification from before a process death`() = runTest {
        // Given - a whistle notification an earlier process posted, and a token of this process's own
        val oldTap = Intent(shadowOf(NotificationIntents(context).forRoute(NotificationRoute.WHISTLES)).savedIntent)
        intents.forRoute(NotificationRoute.WHISTLES)

        // When
        val handled = handler.handle(oldTap)
        val handledAtStart = handler.handleStartingIntent(oldTap)

        // Then - a plain launch: the PIN, then the tab the app opens on
        assertFalse(handled)
        assertFalse(handledAtStart)
        verifyNoInteractions(navigationHandler)
        assertNull(withTimeoutOrNull(100) { handler.tabRequests.first() })
    }

    @Test
    fun `should leave navigation alone for a plain launch`() {
        // When
        val handled = handler.handle(Intent(context, MainActivity::class.java))
        val handledAtStart = handler.handleStartingIntent(Intent(context, MainActivity::class.java))

        // Then
        assertFalse(handled)
        assertFalse(handledAtStart)
        verifyNoInteractions(navigationHandler)
    }

    private fun tap(route: NotificationRoute): Intent = Intent(shadowOf(intents.forRoute(route)).savedIntent)
}

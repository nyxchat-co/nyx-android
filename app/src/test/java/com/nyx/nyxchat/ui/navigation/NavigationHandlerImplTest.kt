package com.nyx.nyxchat.ui.navigation

import com.nyx.nyxchat.ui.Destinations
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NavigationHandlerImplTest {

    private val handler = NavigationHandlerImpl()

    private fun TestScope.collect(events: Flow<NavigationEvent>): List<NavigationEvent> {
        val got = mutableListOf<NavigationEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { events.collect { got += it } }
        return got
    }

    @Test
    fun `should hand an event to every collector so each open activity leaves the lock screen`() = runTest {
        val first = collect(handler.navigationEvents)
        val second = collect(handler.navigationEvents)

        handler.navigateAndClearStack(Destinations.HOME)

        assertEquals(listOf<NavigationEvent>(NavigationEvent.NavigateAndClearStack(Destinations.HOME)), first)
        assertEquals(first, second)
    }

    @Test
    fun `should hold events while nobody collects and give them to the first collector only`() = runTest {
        handler.navigateAndClearStack(Destinations.LOGIN)

        val early = collect(handler.navigationEvents)
        val late = collect(handler.navigationEvents)

        assertEquals(1, early.size)
        assertEquals(0, late.size)
    }

    @Test
    fun `should move only the activity a navigation came from, and every activity for a clear-stack event`() = runTest {
        val left = handler.scoped()
        val right = handler.scoped()
        val leftEvents = collect(left.navigationEvents)
        val rightEvents = collect(right.navigationEvents)

        left.navigate(Destinations.chatRoute("c1"))
        left.navigateUp()
        left.returnToChat(Destinations.chatRoute("c1"), Destinations.NEW_CONTACT)
        left.navigateAndClearStack(Destinations.HOME)

        assertEquals(4, leftEvents.size)
        assertEquals(listOf<NavigationEvent>(NavigationEvent.NavigateAndClearStack(Destinations.HOME)), rightEvents)
    }

    @Test
    fun `should keep a navigation for its own activity while that one is stopped`() = runTest {
        val left = handler.scoped()
        val right = handler.scoped()
        val rightEvents = collect(right.navigationEvents)

        left.navigateUp()
        val leftEvents = collect(left.navigationEvents)

        assertEquals(listOf<NavigationEvent>(NavigationEvent.NavigateUp), leftEvents)
        assertEquals(emptyList<NavigationEvent>(), rightEvents)
    }

    @Test
    fun `should give the events a stopping collector had not applied to the next one`() = runTest {
        // Given - a collector whose dispatcher has not run since the lock reached it
        val stopping = mutableListOf<NavigationEvent>()
        val job = launch(StandardTestDispatcher(testScheduler)) { handler.navigationEvents.collect { stopping += it } }
        testScheduler.runCurrent()
        handler.navigateAndClearStack(Destinations.LOGIN)

        // When - the activity stops first
        job.cancel()
        testScheduler.runCurrent()
        val next = collect(handler.navigationEvents)

        // Then
        assertEquals(emptyList<NavigationEvent>(), stopping)
        assertEquals(listOf<NavigationEvent>(NavigationEvent.NavigateAndClearStack(Destinations.LOGIN)), next)
    }

    @Test
    fun `should never drop a waiting login screen, and drop what came before it`() = runTest {
        handler.navigate(Destinations.NEW_CONTACT)
        handler.navigateAndClearStack(Destinations.LOGIN)
        repeat(100) { handler.navigate(Destinations.chatRoute("c$it")) }

        val events = collect(handler.navigationEvents)

        assertEquals(NavigationEvent.NavigateAndClearStack(Destinations.LOGIN), events.first())
        assertEquals(64, events.size)
        assertEquals(Destinations.chatRoute("c99"), (events.last() as NavigationEvent.Navigate).route)
    }
}

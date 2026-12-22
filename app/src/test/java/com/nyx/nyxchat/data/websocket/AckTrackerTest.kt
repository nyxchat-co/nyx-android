package com.nyx.nyxchat.data.websocket

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * Unit tests for [AckTracker] — the correlation layer that replaced "treat any inbound message
 * whose type contains ack as the ACK I was waiting for".
 *
 * The mediator ACKs a client message with `body.ids` containing the id the client put into its
 * packed message, so these tests pin down that a waiter completes only for *its own* id.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AckTrackerTest {

    private val tracker = AckTracker()

    @Test
    fun `should complete the waiter when the ACK names its message id`() = runTest {
        // Given - a message is registered before it is sent
        val waiter = tracker.register("msg-1")

        val awaiting = async { waiter.await() }

        // When - the mediator ACKs that id
        val matched = tracker.onAckReceived(listOf("msg-1"))
        advanceUntilIdle()

        // Then
        assertEquals("Exactly one waiter should have matched", 1, matched)
        assertTrue("Waiter should be completed", awaiting.isCompleted)
        assertEquals("No waiters should remain registered", 0, tracker.pendingCount)
    }

    @Test
    fun `should leave the waiter pending when the ACK names a different message id`() = runTest {
        // Given
        val waiter = tracker.register("msg-1")

        // When - an ACK arrives for somebody else's message
        val matched = tracker.onAckReceived(listOf("msg-2", "msg-3"))
        advanceUntilIdle()

        // Then - the old code would have treated this as "my ACK"; the tracker must not
        assertEquals("No waiter should have matched", 0, matched)
        assertFalse("Waiter must still be pending", waiter.isCompleted)
        assertEquals(1, tracker.pendingCount)
    }

    @Test
    fun `should complete only the matching waiter when several sends are in flight`() = runTest {
        // Given - three concurrent sends
        val first = tracker.register("msg-1")
        val second = tracker.register("msg-2")
        val third = tracker.register("msg-3")

        // When - the mediator ACKs two of them in one frame
        val matched = tracker.onAckReceived(listOf("msg-1", "msg-3"))
        advanceUntilIdle()

        // Then
        assertEquals(2, matched)
        assertTrue(first.isCompleted)
        assertFalse(second.isCompleted)
        assertTrue(third.isCompleted)
        assertEquals("Only the unmatched waiter remains", 1, tracker.pendingCount)
    }

    @Test
    fun `should time out when no ACK ever arrives`() = runTest {
        // Given
        val waiter = tracker.register("msg-1")

        // When - the caller waits with a timeout and nothing acknowledges the send
        val result = withTimeoutOrNull(10_000L) {
            waiter.await()
            true
        }

        // Then
        assertNull("Waiting should time out rather than hang", result)
    }

    @Test
    fun `should fail outstanding waiters when the socket drops`() = runTest {
        // Given
        val waiter = tracker.register("msg-1")

        // When
        tracker.failAll("WebSocket disconnected")
        advanceUntilIdle()

        // Then - the failure is an IOException, not a CancellationException, so the caller can
        // map it to an error instead of having to re-throw it
        val thrown = runCatching { waiter.await() }.exceptionOrNull()
        assertTrue("Expected IOException but was $thrown", thrown is IOException)
        assertEquals(0, tracker.pendingCount)
    }

    @Test
    fun `should drop a waiter on unregister without completing it`() = runTest {
        // Given
        val waiter = tracker.register("msg-1")

        // When - the caller gave up (timeout path cleans up in a finally block)
        tracker.unregister("msg-1")

        // Then
        assertFalse(waiter.isCompleted)
        assertEquals(0, tracker.pendingCount)
        assertEquals("A late ACK must find nothing to complete", 0, tracker.onAckReceived(listOf("msg-1")))
    }

    @Test
    fun `should return the same waiter when the same id is registered twice`() = runTest {
        // Given / When
        val first = tracker.register("msg-1")
        val second = tracker.register("msg-1")

        // Then
        assertTrue("Re-registering must not orphan the first waiter", first === second)
        assertEquals(1, tracker.pendingCount)
    }

    @Test
    fun `should ignore an ACK that names no ids`() = runTest {
        // Given
        tracker.register("msg-1")

        // When
        val matched = tracker.onAckReceived(emptyList())

        // Then
        assertEquals(0, matched)
        assertEquals(1, tracker.pendingCount)
    }
}

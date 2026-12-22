package com.nyx.nyxchat.data.websocket.control

import com.nyx.nyxchat.domain.websocket.model.ControlResult
import com.nyx.nyxchat.domain.websocket.model.MediatorFeature
import com.nyx.nyxchat.domain.websocket.model.NackCode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for [ControlCorrelator]: the session of the authenticated connection, and the waiters of
 * control requests, each matched only by an answer that arrived on the connection it was sent on
 * (`docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle": ACK and NACK by `body.ids`, a content reply by `body.request_id`).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ControlCorrelatorTest {

    private companion object {
        const val REPLY_TYPE = "https://didcomm.org/navia/1.0/blob-upload-grant"
    }

    private val correlator = ControlCorrelator()

    private val session = MediatorSession(nonce = "nonce-1", features = setOf(MediatorFeature.BLOB))

    // answers

    @Test
    fun `should complete a waiter with Acked when an ACK on its connection names its id`() {
        val waiter = correlator.register(connectionId = 3, id = "req-1") ?: error("not registered")

        val matched = correlator.onAck(connectionId = 3, ids = listOf("other", "req-1"))

        assertEquals(1, matched)
        assertEquals(ControlResult.Acked, waiter.getCompleted())
        assertEquals(0, correlator.pendingCount)
    }

    @Test
    fun `should complete a waiter with the code and retry of a NACK naming its id`() {
        val waiter = correlator.register(connectionId = 3, id = "req-1") ?: error("not registered")

        val matched = correlator.onNack(connectionId = 3, ids = listOf("req-1"), code = NackCode.RATE_LIMITED, retryAfterSeconds = 600)

        assertEquals(1, matched)
        assertEquals(ControlResult.Nacked(NackCode.RATE_LIMITED, 600), waiter.getCompleted())
    }

    @Test
    fun `should complete a waiter with a reply naming it as request_id`() {
        val waiter = correlator.register(connectionId = 3, id = "req-1") ?: error("not registered")

        val matched = correlator.onReply(connectionId = 3, requestId = "req-1", type = REPLY_TYPE, body = "{\"request_id\":\"req-1\"}")

        assertEquals(1, matched)
        assertEquals(ControlResult.Replied(REPLY_TYPE, "{\"request_id\":\"req-1\"}"), waiter.getCompleted())
    }

    @Test
    fun `should leave a waiter pending when the answer arrived on another connection`() {
        val waiter = correlator.register(connectionId = 3, id = "req-1") ?: error("not registered")

        assertEquals(0, correlator.onAck(connectionId = 4, ids = listOf("req-1")))
        assertEquals(0, correlator.onNack(connectionId = 2, ids = listOf("req-1"), code = NackCode.INVALID, retryAfterSeconds = null))
        assertEquals(0, correlator.onReply(connectionId = 4, requestId = "req-1", type = REPLY_TYPE, body = "{}"))

        assertFalse(waiter.isCompleted)
        assertEquals(1, correlator.pendingCount)
    }

    @Test
    fun `should leave a waiter pending when the answer names another id`() {
        val waiter = correlator.register(connectionId = 3, id = "req-1") ?: error("not registered")

        assertEquals(0, correlator.onAck(connectionId = 3, ids = listOf("req-2")))
        assertEquals(0, correlator.onAck(connectionId = 3, ids = emptyList()))
        assertEquals(0, correlator.onReply(connectionId = 3, requestId = "req-2", type = REPLY_TYPE, body = "{}"))

        assertFalse(waiter.isCompleted)
    }

    @Test
    fun `should match one answer per request, so a second answer for the id matches nothing`() {
        val waiter = correlator.register(connectionId = 3, id = "req-1") ?: error("not registered")
        correlator.onNack(connectionId = 3, ids = listOf("req-1"), code = NackCode.GONE, retryAfterSeconds = null)

        assertEquals(0, correlator.onAck(connectionId = 3, ids = listOf("req-1")))
        assertEquals(ControlResult.Nacked(NackCode.GONE, null), waiter.getCompleted())
    }

    // registration

    @Test
    fun `should refuse a second registration of an id that is still waiting`() {
        val first = correlator.register(connectionId = 3, id = "req-1") ?: error("not registered")

        assertNull(correlator.register(connectionId = 3, id = "req-1"))
        assertNull(correlator.register(connectionId = 4, id = "req-1"))

        correlator.onAck(connectionId = 3, ids = listOf("req-1"))
        assertEquals(ControlResult.Acked, first.getCompleted())
    }

    @Test
    fun `should remove only the waiter it is handed, so an earlier attempt cannot drop a later one's`() {
        val first = correlator.register(connectionId = 3, id = "req-1") ?: error("not registered")
        correlator.unregister("req-1", first)
        val second = correlator.register(connectionId = 4, id = "req-1") ?: error("not registered")

        // When - the first attempt unregisters again, as a finally block can after a race
        correlator.unregister("req-1", first)

        // Then - the second attempt still gets its answer
        assertEquals(1, correlator.onAck(connectionId = 4, ids = listOf("req-1")))
        assertEquals(ControlResult.Acked, second.getCompleted())
    }

    @Test
    fun `should leave an unregistered waiter pending, so a late answer matches nothing`() {
        val waiter = correlator.register(connectionId = 3, id = "req-1") ?: error("not registered")
        correlator.unregister("req-1", waiter)

        assertEquals(0, correlator.onAck(connectionId = 3, ids = listOf("req-1")))
        assertFalse(waiter.isCompleted)
        assertEquals(0, correlator.pendingCount)
    }

    // the connection

    @Test
    fun `should publish no connection before the first authentication`() {
        assertNull(correlator.connection.value)
    }

    @Test
    fun `should publish the connection and its session on authentication`() {
        correlator.onAuthenticated(connectionId = 3, session = session)

        assertEquals(MediatorConnection(3, session), correlator.connection.value)
        assertTrue(correlator.connection.value?.lists(MediatorFeature.BLOB) == true)
        assertFalse(correlator.connection.value?.lists(MediatorFeature.PUSH) == true)
    }

    @Test
    fun `should publish a connection without a session for a mediator that sent none`() {
        correlator.onAuthenticated(connectionId = 3, session = null)

        val connection = correlator.connection.value
        assertNotNull(connection)
        assertNull(connection?.session)
        assertFalse(MediatorFeature.entries.any { connection?.lists(it) == true })
    }

    @Test
    fun `should replace the session on the next connection`() {
        correlator.onAuthenticated(connectionId = 3, session = session)
        correlator.onConnectionEnded(connectionId = 3)

        val next = MediatorSession(nonce = "nonce-2", features = emptySet())
        correlator.onAuthenticated(connectionId = 5, session = next)

        assertEquals(MediatorConnection(5, next), correlator.connection.value)
    }

    @Test
    fun `should clear the connection and fail its waiters as lost when it ends`() {
        correlator.onAuthenticated(connectionId = 3, session = session)
        val first = correlator.register(connectionId = 3, id = "req-1") ?: error("not registered")
        val second = correlator.register(connectionId = 3, id = "req-2") ?: error("not registered")

        correlator.onConnectionEnded(connectionId = 3)

        assertNull(correlator.connection.value)
        assertEquals(ControlResult.ConnectionLost, first.getCompleted())
        assertEquals(ControlResult.ConnectionLost, second.getCompleted())
        assertEquals(0, correlator.pendingCount)
    }

    @Test
    fun `should fail the waiters of an earlier connection too when one ends`() {
        val straggler = correlator.register(connectionId = 2, id = "req-old") ?: error("not registered")

        correlator.onConnectionEnded(connectionId = 3)

        assertEquals(ControlResult.ConnectionLost, straggler.getCompleted())
    }

    @Test
    fun `should leave a newer connection and its waiters alone when an older one ends`() {
        correlator.onAuthenticated(connectionId = 5, session = session)
        val waiter = correlator.register(connectionId = 5, id = "req-1") ?: error("not registered")

        correlator.onConnectionEnded(connectionId = 3)

        assertEquals(MediatorConnection(5, session), correlator.connection.value)
        assertFalse(waiter.isCompleted)
        assertEquals(1, correlator.onAck(connectionId = 5, ids = listOf("req-1")))
    }
}

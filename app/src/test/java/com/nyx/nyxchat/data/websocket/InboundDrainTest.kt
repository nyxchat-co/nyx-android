package com.nyx.nyxchat.data.websocket

import com.nyx.nyxchat.constants.AppConstants
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InboundDrainTest {

    private var now = 1_800_000_000_000L
    private val drain = InboundDrain(wallClockMs = { now }, awakeMs = { now })
    private val start = now

    @Test
    fun `the queue has come in once no delivery arrived for the settle time, and only up to then`() {
        drain.onAuthenticated(1)
        now += SETTLE - 1
        assertFalse(drain.isPast(start))
        now += 1
        assertTrue(drain.isPast(start))
        assertFalse(drain.isPast(start + 1))

        // One that arrives, a repeated one too, starts the time again; one of the connection before does not
        drain.onDelivery(1)
        now += SETTLE - 1
        assertFalse(drain.isPast(start))
        drain.onDelivery(0)
        now += 1
        assertTrue(drain.isPast(start))
    }

    @Test
    fun `a handled delivery shows that every earlier one has come, on its own connection only`() {
        drain.onAuthenticated(1)
        settle(1, "later", start + 5)
        settle(1, "earlier", start - 5)
        assertTrue(drain.isPast(start))
        assertFalse(drain.isPast(start + 5))

        drain.onAuthenticated(2)
        settle(1, "later", start + 5)
        assertFalse(drain.isPast(start))
    }

    @Test
    fun `nothing is past a delivery that was read and is not settled, however long ago and whatever came after it`() {
        drain.onAuthenticated(1)
        drain.onRead(1, "waiting", start)
        settle(1, "later", start + 5)
        now += SETTLE
        assertTrue(drain.isPast(start - 1))
        assertFalse(drain.isPast(start))

        // Its next delivery is handled; the estimate of the mediator's clock has moved by then
        drain.onRead(1, "waiting", start - 2)
        drain.onSettled(1, "waiting")
        assertTrue(drain.isPast(start))
    }

    private fun settle(generation: Int, digest: String, receivedAt: Long) {
        drain.onRead(generation, digest, receivedAt)
        drain.onSettled(generation, digest)
    }

    private companion object {
        const val SETTLE = AppConstants.Invite.DRAIN_SETTLE_MS
    }
}

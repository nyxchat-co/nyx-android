package com.nyx.nyxchat.data.websocket

import java.util.concurrent.atomic.AtomicLong

/**
 * How far this device's clock runs ahead of the mediator's, learned on one connection.
 *
 * An inbound message is stamped with the mediator's `received_at`, but the device's own messages
 * carry the device clock. With the device a couple of minutes ahead, a reply the other side sent
 * a second after our message would sort above it. The connection's own reply to the upgrade request
 * carries the mediator's `Date`, which is the clock difference with no queue in it, and [seed] takes
 * it. Every frame shows `now - received_at`, the clock difference plus the time the frame spent on its
 * way, so a frame can only refine the estimate downwards. [adjust] moves a mediator time onto the
 * device clock with it. The estimate starts afresh on every connection, since a clock can be set between two.
 *
 * A frame alone makes no estimate: after a long offline stretch the first ones are hours old, and
 * would all be stamped with the time they were fetched. So it is while a new connection is dialled and
 * a frame of the one before it is still being read, and for good when the reply carries no `Date`.
 */
internal class MediatorClockOffset {

    private val smallest = AtomicLong(NONE)

    /** Forgets the estimate; called when a new connection is dialled. */
    fun reset() = smallest.set(NONE)

    /** Takes the mediator's clock reading [serverTime], seen at device time [now], as the first sample. */
    fun seed(serverTime: Long, now: Long) {
        smallest.accumulateAndGet(now - serverTime) { old, new -> if (old == NONE) new else minOf(old, new) }
    }

    /** [receivedAt] on the device clock, never later than [now]; as it is while there is no estimate. */
    fun adjust(receivedAt: Long, now: Long): Long {
        val offset = smallest.accumulateAndGet(now - receivedAt) { old, new -> if (old == NONE) NONE else minOf(old, new) }
        return minOf(if (offset == NONE) receivedAt else receivedAt + offset, now)
    }

    /** How far this device's clock runs ahead, in milliseconds, or null while there is no estimate. */
    val aheadMs: Long? get() = smallest.get().takeIf { it != NONE }

    private companion object {
        const val NONE = Long.MIN_VALUE
    }
}

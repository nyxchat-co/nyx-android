package com.nyx.nyxchat.data.websocket

import com.nyx.nyxchat.constants.AppConstants

/**
 * How far the mediator's queue has come in on the current connection. The mediator hands it over in
 * the order it took the messages in, a window at a time, so a long queue takes as long as the
 * handlers do, and time alone does not tell that it is empty.
 *
 * @param awakeMs a monotonic clock that stands still while the device sleeps, when nothing can come in
 */
internal class InboundDrain(
    private val wallClockMs: () -> Long,
    private val awakeMs: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private var generation = 0
    private var lastDeliveryAt = 0L
    private var settledUpTo = 0L

    /** When a delivery last arrived or was handled: the mediator sends the next ones once these are ACKed. */
    private var lastWorkAt = 0L

    /** When the mediator took in each delivery that is not settled yet, by the frame's digest, which a repeated one shares. */
    private val unsettled = HashMap<String, Long>()

    /** The connection of [generation] authenticated: its queue starts coming in. */
    @Synchronized
    fun onAuthenticated(generation: Int) {
        this.generation = generation
        lastDeliveryAt = awakeMs()
        lastWorkAt = lastDeliveryAt
        settledUpTo = 0L
        unsettled.clear()
    }

    /** A delivery arrived on the connection of [generation]; what the mediator repeats counts as well. */
    @Synchronized
    fun onDelivery(generation: Int) {
        if (generation != this.generation) return
        lastDeliveryAt = awakeMs()
        lastWorkAt = lastDeliveryAt
    }

    /** The frame of [digest], which the mediator took in at [receivedAt] on the device clock, is read. */
    @Synchronized
    fun onRead(generation: Int, digest: String, receivedAt: Long) {
        if (generation == this.generation) unsettled[digest] = receivedAt
    }

    /** The frame of [digest] was handled and is ACKed. */
    @Synchronized
    fun onSettled(generation: Int, digest: String) {
        if (generation != this.generation) return
        lastWorkAt = awakeMs()
        unsettled.remove(digest)?.let { settledUpTo = maxOf(settledUpTo, it) }
    }

    /**
     * Whether everything the mediator took in before [moment] has come and was handled: none that was read
     * waits for its next delivery, and a later one was handled, or none has arrived for
     * [AppConstants.Invite.DRAIN_SETTLE_MS]. Asked only while the connection is authenticated.
     */
    @Synchronized
    fun isPast(moment: Long): Boolean {
        if (unsettled.values.any { it <= moment }) return false
        val quiet = awakeMs() - lastDeliveryAt >= AppConstants.Invite.DRAIN_SETTLE_MS
        return settledUpTo > moment || (quiet && moment <= wallClockMs() - AppConstants.Invite.DRAIN_SETTLE_MS)
    }

    /** How long nothing has come in or been handled, from the AUTH on, and 0 while a delivery that was read waits. Asked only while the connection is authenticated. */
    @Synchronized
    fun quietMs(): Long = if (unsettled.isEmpty()) awakeMs() - lastWorkAt else 0
}

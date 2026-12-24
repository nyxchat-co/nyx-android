package com.nyx.nyxchat.data.websocket

/**
 * The inbound pipeline's door for a socket other than the main one: a whistle link hands the
 * queued deliveries it reads to [offer], and they go through the one pipeline the main socket's
 * frames use, with the same journal, ratchet, bare allow-list, ordering and handlers
 * ([InboundPipeline]). Only two things differ, and both belong to the [InboundOrigin]: whether
 * the delivery is still wanted, and where its ACK goes.
 */
interface InboundDeliveries {
    /**
     * Queues the queued delivery [frame] that arrived on [origin]'s socket.
     *
     * @return false when the pipeline has no room for it: the caller drops it, closes its socket,
     *   and the mediator redelivers
     */
    fun offer(frame: String, origin: InboundOrigin): Boolean
}

/**
 * Where a delivery that came through [InboundDeliveries.offer] came from, and where it goes back to.
 */
interface InboundOrigin {
    /** The whistle account the socket belongs to; a delivery on it is addressed to this DID alone. */
    val whistleDid: String

    /**
     * True once the socket's session ended (the link was retired or its socket closed for good): a
     * delivery of a retired origin gets no row, no handler and no ACK, and the mediator redelivers it.
     */
    fun isRetired(): Boolean

    /** True for the link of a mailbox account: the only link kind that carries call-lane frames. */
    val isMailbox: Boolean get() = false

    /**
     * The mediator's time [receivedAt] on the device clock, never later than [now], by the clock reading of this
     * origin's own socket: no link lends its estimate to another.
     */
    fun onDeviceClock(receivedAt: Long, now: Long): Long = minOf(receivedAt, now)

    /** Sends the ACK of the delivery [target] on this origin's socket. Returns at once. */
    fun ack(target: String)
}

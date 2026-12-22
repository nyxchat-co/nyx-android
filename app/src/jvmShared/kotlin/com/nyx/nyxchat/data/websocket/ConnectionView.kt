package com.nyx.nyxchat.data.websocket

import okhttp3.WebSocket

/**
 * What the sending and receiving sides read of the connection [WebSocketManager] owns. The state
 * behind it stays guarded by the manager's lock; each answer is a snapshot.
 */
internal interface ConnectionView {
    /** True when [generation] belongs to a connection `disconnect` ended: the app lock or a logout. */
    fun isRetired(generation: Int): Boolean

    /** [isRetired] for a frame that came from its whistle link when it has one, else from the connection it arrived on. */
    fun isRetired(frame: InboundFrame): Boolean = frame.origin?.isRetired() ?: isRetired(frame.generation)

    /** [isRetired] for a decoded message, judged by its origin or its connection the same way. */
    fun isRetired(message: DecodedMessage): Boolean = message.origin?.isRetired() ?: isRetired(message.generation)

    /** Whether the connection of [generation] is the current one and has completed its AUTH. */
    fun authenticatedOn(generation: Int): Boolean

    /** Whether the mediator has ACKed the AUTH of the current connection. */
    fun isAuthenticated(): Boolean

    /** Whether the raw transport is open, authenticated or not. */
    fun isSocketOpen(): Boolean

    /** The socket of the latest dial, or null when there is none. */
    fun currentSocket(): WebSocket?
}

/** What the decode stage reports back to the connection it decodes frames of. */
internal interface ConnectionEvents {
    /** The mediator rejected the AUTH in plain text, so the connection is not usable whatever the socket does next. */
    fun onAuthRejected()

    /**
     * Keeps the session in [ackBody], the body of the mediator's own ACK naming [ackedIds] that
     * arrived on the connection of [generation], when that ACK answers the AUTH of the current
     * connection: only the ACK of the connection AUTH carries the session (`docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle"),
     * and the first such ACK is the one kept. An ACK of another connection, or of anything
     * else, leaves it as it is.
     */
    fun keepSessionOfAuthAck(generation: Int, ackedIds: List<String>, ackBody: String)

    /** Retires the socket of [generation] and dials a new one at once; see `WebSocketManager.forceReconnectLocked`. */
    fun forceReconnect(generation: Int, reason: String, cancelSocket: Boolean)
}

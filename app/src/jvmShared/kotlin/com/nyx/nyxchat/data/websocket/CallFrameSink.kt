package com.nyx.nyxchat.data.websocket

/**
 * Takes the frames of the call lane (`docs/protocols/calls.md`, "On the device"). The call stage hands it each frame whole;
 * [ack] settles a delivery by its `delivery_id` on the connection the frame arrived on. [origin] is the mailbox link
 * that read it, or null for the main socket.
 */
fun interface CallFrameSink {
    suspend fun onCallFrame(frame: String, origin: InboundOrigin?, ack: (String) -> Unit)

    /** The mediator's own `call-ring-dismissed` on the main socket's connection [connectionId], for the relay [requestId]. */
    suspend fun onRingDismissed(connectionId: Int, requestId: String) = Unit
}

package com.nyx.nyxchat.domain.websocket.model

/**
 * Outcome of sending a DIDComm message and waiting for the mediator's answer.
 *
 * The mediator answers a client message with an ACK, or a NACK, whose `body.ids` array contains
 * the `id` the client put inside its packed message (for a peer message, the id of its forward,
 * `RoutedFrame.ackId`), so an answer can be correlated to exactly one outbound message instead of
 * "any message whose type contains ack".
 */
sealed interface AckResult {
    /** The mediator ACKed the exact message id we sent. */
    data object Acked : AckResult

    /**
     * The mediator refused the message and said why. A NACKed frame had no effect, so sending it
     * again is safe.
     *
     * @property code why it was refused
     * @property retryAfterSeconds `retry_after_s`, when the NACK carried one
     * @property closed the DID a forward was for is closed ([NackCode.GONE] only)
     */
    data class Nacked(val code: NackCode, val retryAfterSeconds: Long?, val closed: Boolean = false) : AckResult

    /** No matching ACK arrived within the timeout. */
    data object TimedOut : AckResult

    /** The socket was not usable when the send was attempted. */
    data object NotConnected : AckResult

    /** The socket dropped (or the send failed) while waiting. */
    data class Failed(val reason: String) : AckResult
}

/**
 * Returns normally for [AckResult.Acked] and throws for every other result, the way a send that
 * does not reach the mediator's queue reads to its caller, none of them carrying text of the frame:
 * a [MediatorNackedException] for a NACK (the frame had no effect), a [SendUnconfirmedException]
 * for [AckResult.TimedOut] and [AckResult.Failed] (the frame was written and its fate is unknown),
 * and a plain [IllegalStateException] for [AckResult.NotConnected] (nothing was written).
 */
fun AckResult.requireAcked() {
    when (this) {
        is AckResult.Acked -> Unit
        is AckResult.Nacked -> throw MediatorNackedException(code, retryAfterSeconds, closed)
        is AckResult.TimedOut -> throw SendUnconfirmedException("The mediator did not answer in time")
        is AckResult.NotConnected -> throw IllegalStateException("WebSocket is not connected")
        is AckResult.Failed -> throw SendUnconfirmedException("The send failed: $reason")
    }
}

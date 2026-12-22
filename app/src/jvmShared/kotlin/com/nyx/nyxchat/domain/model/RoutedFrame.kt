package com.nyx.nyxchat.domain.model

/**
 * A peer message packed for the own mediator: a sealed-sender `routing/2.0/forward` whose
 * recipient's DID document names that mediator.
 *
 * @property frame the frame to write to the socket
 * @property ackId the id of the forward. The mediator answers it with an ACK or a NACK naming
 *   this id, so a sender knows whether the frame was queued, or why it was refused.
 * @property via the mailbox DID the frame was packed from: it goes on that mailbox's own link and on no
 *   other socket. Null for a frame of the main account.
 */
data class RoutedFrame(
    val frame: String,
    val ackId: String,
    val via: String? = null,
) {
    /** The size only: the frame is ciphertext addressed to a peer, and the id names it for the mediator. */
    override fun toString(): String = "RoutedFrame(frameLength=${frame.length})"
}

package com.nyx.nyxchat.domain.whistle.model

/**
 * Where the link of one whistle account stands (`docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle"). The
 * chat reads it to say why a message has not left: a send into a whistle never waits on the
 * caller, it stays `SENDING` and the link sends it once it is [Authenticated].
 *
 * `Idle -> WaitingForTor -> Connecting -> Authenticated -> Draining -> Idle`.
 */
sealed interface WhistleLinkState {
    /** No socket and nothing that asks for one. */
    data object Idle : WhistleLinkState

    /**
     * The link has a reason to connect and Tor is not ready: nothing is dialled, resolved or
     * packed until it is. [sinceElapsedMs] is the monotonic time the wait began.
     */
    data class WaitingForTor(val sinceElapsedMs: Long) : WhistleLinkState

    /** Dialling, or waiting for the mediator's hello, solving its proof of work, or for the AUTH's ACK. */
    data object Connecting : WhistleLinkState

    /** The mediator accepted the AUTH: sends and deliveries go through. */
    data object Authenticated : WhistleLinkState

    /** The whistle is being retired: the socket stays until its last ACK is written, then closes. */
    data object Draining : WhistleLinkState
}

/** A whistle that is not closed: [whistleDid] is our own account in it, [conversationId] its thread. */
data class LinkedWhistle(val whistleDid: String, val conversationId: String) {
    /** The ids only would still name a thread; neither is printed. */
    override fun toString(): String = "LinkedWhistle"
}

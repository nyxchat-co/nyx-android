package com.nyx.nyxchat.domain.control

/**
 * The one way a control frame leaves the device: packed for a recipient, written on the socket and
 * confirmed by the mediator's ACK, the path a chat message takes. A port, so the outbox that
 * owns the retries is tested without Navia or a socket.
 */
interface ControlWire {

    /**
     * Sends [envelope], a DIDComm document, from [from] to [to] and waits for the mediator's answer.
     * It never throws except for cancellation: every other failure is a [WireResult].
     *
     * @param dial whether a mailbox link of [from] that is down may be dialled for this frame; without it such a send is
     *   [WireResult.HELD] and leaves no demand behind
     */
    suspend fun send(envelope: String, from: String, to: String, dial: Boolean = true): WireResult
}

/** How one send of a control frame ended, in the terms the outbox acts on. */
enum class WireResult {
    /** The mediator queued the frame: the row it came from is done. */
    ACKED,

    /** The pair has no Olm session yet; the session's arrival is the signal to try again, and no attempt is spent. */
    NO_SESSION,

    /** The frame can never be accepted as it is (a refusal that repeating does not change): the row is dropped. */
    REFUSED,

    /** The frame was written and the outcome is unknown, it could not be packed this time, or payment was wanted again right after a token was spent: the row stays. */
    UNCONFIRMED,

    /** The mediator wants the recipient paid for and no token does: the row waits, and only the frames to this recipient wait with it. */
    UNPAID,

    /** Nothing can be sent now (no connection, a rate limit, an update owed, the app locked): the pass stops and the row stays. */
    HELD,
}

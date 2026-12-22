package com.nyx.nyxchat.domain.websocket.model

/**
 * A frame was written to the socket, and the mediator's answer did not come: the wait timed out or
 * the connection dropped under it ([AckResult.TimedOut], [AckResult.Failed]). The frame may or may
 * not have reached the mediator's queue, so a caller that undoes local state the peer may already
 * act on (a pending conversation, a minted DID) must not undo it for this; a caller that sends the
 * frame again must be safe to repeat.
 *
 * A subtype of [IllegalStateException], like every other send that did not reach the mediator's
 * queue, so a caller that treats those alike treats this one so too. The message carries no text
 * of the frame.
 */
class SendUnconfirmedException(message: String) : IllegalStateException(message)

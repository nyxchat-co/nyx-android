package com.nyx.nyxchat.data.websocket

import com.nyx.nyxchat.data.ratchet.RatchetFrame
import com.nyx.nyxchat.domain.model.MessageId

// The records the inbound pipeline passes between its stages.

/** [DecodedMessage.chargedChars] of a message whose frame held no share of the inbound budget. */
internal const val NO_CHARGE = -1

/**
 * One raw frame as the listener of the connection of [generation] received it.
 *
 * @property generation the connection generation the frame arrived on, which decides whether
 *   the frame belongs to a connection `disconnect` ended ([ConnectionView.isRetired]); 0 and unused
 *   for a frame that came through [InboundQueues.offer]
 * @property origin the whistle link that handed the frame over ([InboundQueues.offer]), or null for a frame of
 *   the main socket. A frame with an origin is retired, ACKed and judged by the origin, never by
 *   a connection generation, and reaches no waiter of the main connection.
 * @property endsConnection true for the mark [InboundQueues.endConnection] queues behind the last
 *   control frame of the connection of [generation]; it has no text
 */
internal class InboundFrame(
    val text: String,
    val generation: Int,
    val origin: InboundOrigin? = null,
    val endsConnection: Boolean = false,
) {
    /**
     * True while the frame, or the message decoded from it, holds a share of the inbound budget
     * ([InboundQueues]). Set on admission and read by the stage that meets the frame; a frame
     * handed back to the main lane keeps its share.
     */
    @Volatile
    var charged = false

    /**
     * Passes the frame's share of the budget on to the message decoded from it: the characters
     * to carry in [DecodedMessage.chargedChars], and none left for the stage that decoded it to
     * release. [NO_CHARGE] for a frame that holds no share.
     */
    fun holdCharge(): Int {
        if (!charged) return NO_CHARGE
        charged = false
        return text.length
    }
}

/**
 * One message ready for the handlers.
 *
 * @property handlerJson the document every handler receives: [InboundMessageJson.build]'s
 *   document for a message that unpacked; empty for a frame that failed to unpack, which has
 *   no handler
 * @property messageId the DIDComm message id the dispatch stage holds to the protocol ([MessageId]) and then
 *   journals under, with [senderDid]; null for a frame that failed to unpack
 * @property senderDid the proven `from` of the unpacked message, null for a frame that failed to unpack
 * @property frameDigest the journal key of the frame ([FrameDigest]); null for a frame that failed to unpack
 * @property ackTarget what to ACK once the handlers have returned. An ACK-typed frame carries
 *   its mediator `delivery_id` when it arrived as a queued delivery, and null otherwise (the
 *   mediator's own ACK, which stays unACKed). A frame that failed to unpack is queued only
 *   when [FrameDecoder] settles it, and carries its mediator `delivery_id`.
 * @property generation the connection generation the frame arrived on. The dispatch stage and the
 *   ACK drop the message once `disconnect` has retired it ([ConnectionView.isRetired]).
 * @property transportOnly true for an unpacked ACK- or NACK-typed frame, for every direct
 *   frame of the mediator's and for a frame that failed to unpack. The dispatch stage treats it as
 *   transport only: it is ACKed by [ackTarget] when it has one, and never recorded or handed to
 *   a handler.
 * @property chargedChars the characters of the frame it was decoded from, which hold their share
 *   of the inbound budget until the dispatch stage is done with the message
 *   ([InboundQueues.release]); [NO_CHARGE] when the frame held none
 * @property type the DIDComm type of the unpacked message; null for a frame that failed to unpack
 * @property ratchetFrame the frame of type `navia-ratchet/1.0/msg`, still sealed: [handlerJson]
 *   is empty and [messageId] is the random outer id until the journal transaction has decrypted
 *   it; null for every other message
 * @property receivedAt the mediator's receive time of the delivery, on this device's clock; the
 *   handler document of a ratchet frame is built from it after the decrypt
 * @property origin the whistle link the delivery arrived on, or null for the main socket: its
 *   retire check and its ACK are the origin's
 */
internal class DecodedMessage(
    val handlerJson: String,
    val messageId: String?,
    val ackTarget: String?,
    val generation: Int,
    val transportOnly: Boolean,
    val senderDid: String? = null,
    val frameDigest: String? = null,
    val chargedChars: Int = NO_CHARGE,
    val type: String? = null,
    val ratchetFrame: RatchetFrame? = null,
    val receivedAt: Long? = null,
    val origin: InboundOrigin? = null,
)

/** How one run of the handlers over a message ended. */
internal enum class HandlerOutcome {
    /** Every handler returned. */
    COMPLETED,

    /** A handler threw, with the session still open. */
    FAILED,

    /** The session closed under the handlers (the key gate refused a Navia open, the database refused a query, or `disconnect` ended the connection), so the run says nothing about the message. */
    INTERRUPTED,
}

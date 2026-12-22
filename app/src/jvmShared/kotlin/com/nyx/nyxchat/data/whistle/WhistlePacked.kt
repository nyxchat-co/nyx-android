package com.nyx.nyxchat.data.whistle

/**
 * A frame packed from a whistle account, for the whistle link's socket and no other.
 *
 * It is not a [com.nyx.nyxchat.domain.model.RoutedFrame] and holds no public text: the frame leaves
 * only through [writeTo], which [WhistleLink] calls with its own socket, so no send function of the
 * main socket can take one, by type. `NaviaManager.packWhistle*` are the only producers, and they
 * pack for a whistle account alone.
 *
 * @property whistleDid the account the frame was packed from, which is the link that may write it
 * @property ackId the id the mediator's ACK or NACK names, for a routed frame; null for a direct one
 */
class WhistlePacked internal constructor(
    internal val whistleDid: String,
    private val text: String,
    internal val ackId: String?,
) {
    /** The frame's length in characters. */
    internal val length: Int get() = text.length

    /** Writes the frame to [sink]; the result is the sink's. */
    internal fun writeTo(sink: WhistleSink): Boolean = sink.write(text)

    /** The size only: the frame is ciphertext for a peer or the mediator. */
    override fun toString(): String = "WhistlePacked(length=$length)"
}

/** Where a [WhistlePacked] is written: the socket of one whistle link. */
internal fun interface WhistleSink {
    fun write(text: String): Boolean
}

/**
 * The authcrypted frame a mailbox account packed for a peer, to ride inside a control frame of that mailbox's own link
 * (a call signal). It is not a string the main socket can take: `NaviaManager.packPeerDirectIfOpen` is the only producer
 * and packs for a whistle or mailbox DID alone.
 */
class PeerDirectPacked internal constructor(
    internal val mailboxDid: String,
    private val text: String,
) {
    /** The frame as the JWE the control frame carries. */
    internal fun jwe(): String = text

    override fun toString(): String = "PeerDirectPacked(length=${text.length})"
}

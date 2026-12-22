package com.nyx.nyxchat.data.websocket

import java.security.MessageDigest

/**
 * The key of the inbound journal (`inbox_journal.frame_digest`): the SHA-256 of an inbound frame
 * as the mediator stored it, in lowercase hex.
 *
 * It is taken over [MediatorEnvelope.Inbound.redeliveryKey], the encrypted frame before the unpack
 * without the `delivery_id` the mediator mints afresh for every delivery, so every delivery of one
 * stored frame has the same digest, and the frame's plaintext never enters it.
 */
internal object FrameDigest {

    /** The digest of [redeliveryKey], 64 hex characters. */
    fun of(redeliveryKey: String): String = MessageDigest.getInstance("SHA-256")
        .digest(redeliveryKey.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
}

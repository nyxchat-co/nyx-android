package com.nyx.nyxchat.domain.model

/**
 * The DIDComm message id rule of `docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle": 1–[MAX_CHARS] printable ASCII
 * characters, `!` through `~`.
 *
 * The id is unique per sender, so with the sender's DID it is the receiver's storage and
 * de-duplication key: `messages.wire_id`, with `messages.sender_id`. The organisation gateway holds
 * every inbound id to this rule (`validate_message_id` in the organisation gateway `src/whistle/protocol.rs`)
 * and ACKs and drops, unread, a message whose id falls outside it. The app applies the same rule
 * as a receiver: `InboundPipeline.dispatch` drops such a message with an ACK before its first
 * database write, checking only the top-level id. Basic messages and the whistle accept and close
 * check their top-level id again for a frame that reaches them past that gate. A `delivered`
 * receipt checks each of its `body.ids`, which the gate never sees, before it caps them at 256.
 *
 * Every id the app mints is a UUID v4 string (36 characters), which the rule admits. Pure Kotlin,
 * so the domain handlers and the data layer share this one definition.
 */
object MessageId {

    /** The longest id, in characters: the gateway's `MAX_MESSAGE_ID_CHARS`. */
    const val MAX_CHARS = 128

    private const val FIRST_PRINTABLE = '!'
    private const val LAST_PRINTABLE = '~'

    /**
     * True when [id] has 1–[MAX_CHARS] characters and every one of them is printable ASCII
     * (`!` through `~`).
     *
     * Once every character is ASCII each one is a single byte, so the length check here counts
     * exactly what the gateway's byte count does.
     */
    fun isValid(id: String): Boolean = id.length in 1..MAX_CHARS && id.all { it in FIRST_PRINTABLE..LAST_PRINTABLE }
}

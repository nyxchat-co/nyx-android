package com.nyx.nyxchat.domain.websocket.model

/**
 * The `code` of the mediator's NACK, `https://didcomm.org/navia/1.0/nack` (`docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle").
 * A NACKed frame had no effect, save the two exceptions the protocol
 * names under "Control frames".
 *
 * @property wire the code as the NACK spells it
 */
enum class NackCode(val wire: String) {
    /** The `id` or the body fails validation. */
    INVALID("invalid"),

    /** `body.session` is not this connection's nonce. */
    STALE_SESSION("stale_session"),

    /** The id was already processed; nothing was done again. */
    REPLAYED("replayed"),

    /** Not allowed for this sender or account. */
    FORBIDDEN("forbidden"),

    /** Over the frame budget (`docs/protocols/attachments.md`, "Limits"). */
    TOO_LARGE("too_large"),

    /** Over a limit; the NACK may say when to retry. */
    RATE_LIMITED("rate_limited"),

    /** The target no longer exists. */
    GONE("gone"),

    /** The call target is not callable (`docs/protocols/calls.md`, "Mediator control plane"). */
    NOT_CALLABLE("not_callable"),

    /**
     * The connection's build is older than the mediator's `min_client` for its platform. Only a
     * forward is refused for it; the connection still receives, ACKs and advertises. It carries no
     * `retry_after_s`: it ends when the app is updated, or the mediator lowers `min_client`.
     */
    UPDATE_REQUIRED("update_required"),

    /** The target DID has no `in` (or, for a ring, `ring`) mark this epoch. It never carries `retry_after_s` (`docs/protocols/pay.md`, "Refusal"). */
    PAYMENT_REQUIRED("payment_required"),

    /** Temporarily unable; the NACK may say when to retry. Every code this app does not know reads as this one. */
    UNAVAILABLE("unavailable"),
    ;

    /** Whether a NACK with this code may carry `retry_after_s`: only [RATE_LIMITED] and [UNAVAILABLE] do. */
    val mayCarryRetryAfter: Boolean
        get() = this == RATE_LIMITED || this == UNAVAILABLE

    companion object {
        /**
         * The code spelled exactly [wire], case included. Any other value, null and blank included,
         * reads as [UNAVAILABLE], as the protocol tells a client to read a code it does not know.
         */
        fun fromWire(wire: String?): NackCode = entries.firstOrNull { it.wire == wire } ?: UNAVAILABLE
    }
}

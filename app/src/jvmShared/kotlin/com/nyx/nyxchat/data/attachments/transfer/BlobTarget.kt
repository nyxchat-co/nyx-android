package com.nyx.nyxchat.data.attachments.transfer

/**
 * A blob transport of `docs/protocols/attachments.md`, "Mediator control frames and transport", by the name a grant request lists it under
 * (`transports`) and a grant names it by (`transport`).
 *
 * @property wire the name on the wire
 */
enum class BlobTransport(val wire: String) {
    /** `/blob/v1/{handle}` on the pinned mediator origin: every transfer. */
    RELAY("relay"),
    ;

    companion object {
        /** The transport named exactly [name], or null for any other value. */
        fun fromWire(name: String?): BlobTransport? = entries.firstOrNull { it.wire == name }
    }
}

/**
 * Where one granted transfer goes, as a grant names it (`docs/protocols/attachments.md`, "Mediator control frames and transport").
 *
 * Each value is a capability: a relay handle with its token lets anyone holding them read or
 * write the object on the mediator. So [toString] names the transport only, and no log line,
 * exception message or state dump carries the handle or the token.
 */
sealed interface BlobTarget {
    val transport: BlobTransport

    /**
     * A `relay` grant.
     *
     * @property handle the per-grant handle of `/blob/v1/{handle}`, 22 characters of base64url; the
     *   URL is built from it on the pinned mediator origin ([BlobUrlPolicy.relayUrl]), never taken
     *   from the grant
     * @property token the bearer token, base64url of 32 bytes; it travels only in the
     *   `Authorization` header, never in a URL
     */
    class Relay(val handle: String, val token: String) : BlobTarget {
        override val transport: BlobTransport get() = BlobTransport.RELAY

        override fun toString(): String = "BlobTarget.Relay"
    }
}

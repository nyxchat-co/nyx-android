package com.nyx.nyxchat.domain.websocket.model

/**
 * A feature the mediator can list in a connection's session (`docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle", "The
 * connection's session"). A control type, or an advertise member, goes out only on a connection
 * whose session lists its feature: a mediator ACKs a type it does not serve like any other unknown
 * frame, so an ACK proves nothing for a type whose feature is not listed.
 *
 * @property wire the name the session lists the feature under
 */
enum class MediatorFeature(val wire: String) {
    /** Blob grants and transports, `navia/1.0/blob-*` (`docs/protocols/attachments.md`). */
    BLOB("blob/1"),

    /** `navia/1.0/call-relay`, the call lane, and `navia/1.0/call-auth` on a mailbox link, and the advertise members `call` and `call_auth` (`docs/protocols/calls.md`, "Mediator control plane"). */
    CALL("call/2"),

    /** `navia/1.0/ice-servers-request`, `ice-servers` and `ice-servers-release` (`docs/protocols/calls.md`, "Mediator control plane"). */
    ICE_SERVERS("ice-servers/1"),

    /** `navia/1.0/gcall-open`, the room a group call is opened in, and `POST /gcall/join` (`docs/protocols/group-calls.md`). */
    GCALL("gcall/1"),

    /** `navia/1.0/push-register` and `push-unregister`, and the advertise members `class` and `wake` (`docs/protocols/push.md`, "Registration"). */
    PUSH("push/1"),

    /**
     * `push-register` for the platform `unifiedpush` (WebPush to a distributor's endpoint), and the session's
     * `vapid` member (`docs/protocols/push.md`, "Registration"). The mediator lists it only with [PUSH], and never on a whistle's session.
     */
    UNIFIED_PUSH("unifiedpush/1"),

    /** `navia/1.0/prekey-put`, `prekey-get` and `prekey`: the ML-KEM key of a pending QR or link invite, kept 26 hours so the scanner can fetch it and check it against the code's `kh`. */
    PREKEY("prekey/1"),

    /** `navia/1.0/slot-put`, `slot-take`, `slot-get`, `slot-drop` and `slot`: the sealed invite of a one-time word code, in a slot the requester takes once (`docs/protocols/word-codes.md`). Never listed for a whistle. */
    SLOT("slot/1"),

    /** `navia/1.0/fund` and `funded`, and the session's `pay` member (`docs/protocols/pay.md`). Never listed for a whistle. */
    PAY("pay/1"),

    /** `navia/1.0/did-close` and `did-closed`: the closings of a removed linked device's DIDs. Listed on the main and the mailbox sessions. */
    CLOSE("close/1"),

    /** `push-register` with the platform `wakelog`: a mailbox's tag key for the public wake log (`docs/protocols/mailboxes.md`, "The wake log"). */
    WAKELOG("wakelog/1"),
    ;

    companion object {
        /** The feature the session lists as [name], or null for a name this app does not know, which it ignores. */
        fun fromWire(name: String): MediatorFeature? = entries.firstOrNull { it.wire == name }
    }
}

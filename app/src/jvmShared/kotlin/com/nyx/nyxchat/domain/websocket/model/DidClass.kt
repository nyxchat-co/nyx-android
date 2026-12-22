package com.nyx.nyxchat.domain.websocket.model

/**
 * The advertise member `class` (`docs/protocols/push.md`, "Advertise attributes and hints", `docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle"): the kind
 * a message wake for the advertised DID carries. It needs `push/1` on the connection.
 *
 * @property wire the class as the advertise spells it
 */
enum class DidClass(val wire: String) {
    /** Our DID on an ACTIVE DIRECT conversation, and our group DID: "New message". */
    CHAT("chat"),

    /** The DID of an invite still pending, and our DID on a PENDING DIRECT conversation: "New connection". */
    CONNECTION("connection"),
}

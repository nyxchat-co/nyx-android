package com.nyx.nyxchat.domain.whistle.model

/**
 * `body.reason` of a `navia-whistle/1.0/close` message (`docs/protocols/whistles.md`, "Handshake messages").
 */
enum class WhistleCloseReason(val wireValue: String) {
    RESOLVED("resolved"),
    NO_ACTION("no_action"),
    SOURCE_LEFT("source_left"),
    POLICY("policy"),
    EXPIRED("expired"),
    ;

    companion object {
        fun fromWire(value: String?): WhistleCloseReason? = entries.firstOrNull { it.wireValue == value }
    }
}

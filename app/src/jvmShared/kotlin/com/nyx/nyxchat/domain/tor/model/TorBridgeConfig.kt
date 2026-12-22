package com.nyx.nyxchat.domain.tor.model

/**
 * The bridge choice (`docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle").
 * Nyx connects to Tor directly and switches to a bridge by itself when Tor is blocked; this is what
 * the person chose on top of that. [webtunnelLines] is the text of the webtunnel bridge lines, one per row, used in place of Snowflake; blank means none.
 * [toString] gives a count: a bridge address is something to keep out of a log line.
 */
data class TorBridgeConfig(val webtunnelLines: String = "") {
    override fun toString(): String = "TorBridgeConfig(lines=${webtunnelLines.lineSequence().count { it.isNotBlank() }})"
}

/** The text is not a list of webtunnel bridge lines. No message: it would hold the lines. */
class InvalidTorBridgesException : IllegalArgumentException("The bridge lines are not webtunnel lines")

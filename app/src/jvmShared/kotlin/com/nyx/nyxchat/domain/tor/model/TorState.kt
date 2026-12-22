package com.nyx.nyxchat.domain.tor.model

/**
 * Where Tor stands, as the Tor settings screen says it. Tor carries the traffic of anonymous
 * whistles only (`docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle").
 */
sealed interface TorState {
    /** Nothing runs: not started yet, stopped, or reset. */
    data object Off : TorState

    /** The client is building its picture of the network; [percent] is 0 to 100. */
    data class Connecting(val percent: Int) : TorState

    /** A connection to the mediator's onion service can go through. */
    data object Connected : TorState

    /** Tor did not start or is stuck; [reason] is what the person can do about it. */
    data class Failed(val reason: TorFailure) : TorState
}

/** The way the Tor client reaches the network. */
enum class TorVia { DIRECT, SNOWFLAKE, WEBTUNNEL }

/**
 * The route Tor runs on. [via] is [TorVia.DIRECT] while nothing runs; [offline] is a phone with
 * no network, which no route fixes; [unreachable] is a full round of routes that all failed.
 */
data class TorRouteState(
    val via: TorVia = TorVia.DIRECT,
    val offline: Boolean = false,
    val unreachable: Boolean = false,
)

/** Why Tor is not connected, in the groups that call for different things from the person. */
enum class TorFailure {
    /** The phone has no network. */
    OFFLINE,

    /** The network keeps Tor out: a bridge may help. */
    BLOCKED,

    /** The phone's date or time is far off, which Tor cannot work with. */
    CLOCK_SKEWED,

    /** The bridge, or the transport behind it, did not start. */
    BRIDGE,

    /** Tor cannot start in this build or on this phone. */
    UNAVAILABLE,

    /** Any other reason. */
    OTHER,
}

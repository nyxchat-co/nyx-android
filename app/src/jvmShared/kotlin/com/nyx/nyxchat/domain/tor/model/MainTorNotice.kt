package com.nyx.nyxchat.domain.tor.model

/**
 * What a chat says while all chats go through Tor and the connection to the mediator is not up
 * ("Use Tor for all chats"): the messages written meanwhile stay queued and go out on connecting.
 */
enum class MainTorNotice {
    /** Not connected yet, but not for long enough to say so: the chats show nothing. */
    QUIET,

    /** Connecting through Tor. */
    CONNECTING,

    /** Connecting through a bridge Nyx chose by itself, because Tor seems blocked here. */
    BRIDGING,

    /** The wait has gone on longer than usual; the Tor settings are offered. */
    STALLED,
}

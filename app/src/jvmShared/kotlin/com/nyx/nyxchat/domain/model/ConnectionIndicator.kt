package com.nyx.nyxchat.domain.model

/**
 * What the connection strip at the top of the app says. The mediator socket is the truth: the
 * strip is hidden while it is authenticated, whatever the system reports about the network.
 */
enum class ConnectionIndicator {
    /** The socket is authenticated, the session is not open, or the drop is too short to mention. */
    HIDDEN,

    /** The socket is down and the system reports no usable network. */
    WAITING_FOR_NETWORK,

    /** The socket is down although the system reports a network: the app is dialling or re-authenticating. */
    CONNECTING,

    /** As [CONNECTING], while all chats go through Tor ("Use Tor for all chats") and the wait is young. */
    CONNECTING_THROUGH_TOR,

    /** As [CONNECTING_THROUGH_TOR], through a bridge Nyx chose because Tor seems blocked. */
    TOR_BRIDGING,

    /** As [CONNECTING_THROUGH_TOR], once the wait has gone on longer than usual; the Tor settings are offered. */
    TOR_STALLED,
}

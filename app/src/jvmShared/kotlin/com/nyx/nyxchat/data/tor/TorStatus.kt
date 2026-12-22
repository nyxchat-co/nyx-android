package com.nyx.nyxchat.data.tor

/**
 * Where the Tor client is, as the app sees it. [TorController.status] holds the current one.
 *
 * [Failed] carries a fixed code (navia-tor's stall codes such as `offline` or `blocked`, its error
 * codes such as `client_init`, or one of the controller's own: `no_onion_hosts`,
 * `invalid_bridge_line`, `pt_start_failed`). A code never names an onion host, a bridge address or
 * a relay. A stall can clear on its own, so [Failed] is followed by [Bootstrapping] or [Ready]
 * when it does.
 */
sealed interface TorStatus {
    /** Nothing is running: not started yet, stopped, or wiped. */
    data object Off : TorStatus

    /** The client is building its picture of the network; [percent] is 0 to 100. */
    data class Bootstrapping(val percent: Int) : TorStatus

    /** Circuits can be built: a connection to an onion host can go through. */
    data object Ready : TorStatus

    /** The client could not start, or stalled while bootstrapping. */
    data class Failed(val reason: String) : TorStatus
}

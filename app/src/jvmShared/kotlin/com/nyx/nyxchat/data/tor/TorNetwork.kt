package com.nyx.nyxchat.data.tor

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * What the Tor controller reads of the phone's network, and nothing else: it makes no request to
 * find out whether the network works.
 */
interface TorNetwork {
    /** A default network with internet exists, is not blocked for this app and is not a captive portal. Validation is not asked for: the system's own check is blocked where Tor is. */
    val online: StateFlow<Boolean>

    /** The default network is now another one. The first report after registering is not a change. */
    val changes: Flow<Unit>
}

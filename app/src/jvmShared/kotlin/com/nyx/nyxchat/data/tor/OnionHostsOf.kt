package com.nyx.nyxchat.data.tor

import com.nyx.nyxchat.utils.logging.Logger

/**
 * The list in [raw]. `verifyOnionHosts` refuses to build a value that does not parse, so a
 * bad value here is only a build made some other way. Whatever goes wrong while parsing
 * degrades to no address (Tor then reports `no_onion_hosts` and no whistle path starts it)
 * rather than throwing inside the Hilt graph, which would take down every screen.
 */
fun onionHostsOf(raw: String): OnionHosts = try {
    OnionHosts.parse(raw)
} catch (e: InvalidOnionHostsException) {
    Logger.e("OnionHosts", "The onion host list in this build is not valid: ${e.reason}")
    OnionHosts.NONE
} catch (e: Exception) {
    Logger.e("OnionHosts", "The onion host list in this build could not be read: ${e.javaClass.simpleName}")
    OnionHosts.NONE
}

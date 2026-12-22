package com.nyx.nyxchat.data.network

/** A client of the app that talks to clearnet hosts: the route turning to Tor stops what it has in flight. */
interface ClearnetTraffic {
    fun cancelInFlight()
}

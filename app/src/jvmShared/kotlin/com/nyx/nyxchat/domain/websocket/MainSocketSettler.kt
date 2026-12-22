package com.nyx.nyxchat.domain.websocket

/** What the data layer may ask of the main socket when the set of main-bound receive DIDs changes. */
interface MainSocketSettler {
    /** Connects or closes the main socket to match the receive DIDs that need it. */
    suspend operator fun invoke()

    /** Connects the main socket before a main-bound DID is advertised, and waits for it to be up. */
    suspend fun bringUp()
}

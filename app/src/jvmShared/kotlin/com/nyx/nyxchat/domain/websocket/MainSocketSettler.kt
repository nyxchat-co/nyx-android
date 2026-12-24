package com.nyx.nyxchat.domain.websocket

/** What the data layer may ask of the main socket when the set of main-bound receive DIDs changes. */
interface MainSocketSettler {
    /** Connects or closes the main socket to match the receive DIDs that need it. */
    suspend operator fun invoke()

    /** Connects the main socket before a main-bound DID is advertised, and waits for it to be up. */
    suspend fun bringUp()

    /** [bringUp] when the receive DIDs do not keep the main socket up by themselves: an answer that waited is about to go out. No settle closes it until [stopDraining]. */
    suspend fun bringUpIfUnwanted()

    /** Counts the DIDs that only wait as well until [stopDraining], and connects when one needs the main socket. @return whether one does */
    suspend fun startDraining(): Boolean

    suspend fun stopDraining()
}

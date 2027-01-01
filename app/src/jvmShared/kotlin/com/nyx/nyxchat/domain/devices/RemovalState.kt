package com.nyx.nyxchat.domain.devices

import kotlinx.coroutines.flow.Flow

/** What the Linked devices screen says of removing a device. */
interface RemovalState {

    /** The linked devices that have given no closing of their DIDs. */
    fun observeUncuttable(): Flow<Set<String>>

    /** How many contacts have not been told of a removed device yet. */
    fun observeUntold(): Flow<Int>

    /** Whether the closings of a removed device are still held. */
    fun observeHeld(): Flow<Boolean>

    /** Whether a contact not told yet still waits for the next frame to it, which "lost or stolen" would end. */
    fun observeWaiting(): Flow<Boolean>

    /** What a removal left waiting for the next frame to its contact goes at once. */
    suspend fun tellNow()
}

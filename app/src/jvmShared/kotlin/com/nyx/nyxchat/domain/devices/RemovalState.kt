package com.nyx.nyxchat.domain.devices

import kotlinx.coroutines.flow.Flow

/** What the Linked devices screen says of removing a device. */
interface RemovalState {

    /** The linked devices that have given no closing of their DIDs. */
    fun observeUncuttable(): Flow<Set<String>>

    /** How many contacts have not been told of a removed device yet. */
    fun observeUntold(): Flow<Int>
}

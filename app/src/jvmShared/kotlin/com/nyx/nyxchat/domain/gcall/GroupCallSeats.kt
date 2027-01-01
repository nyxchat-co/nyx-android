package com.nyx.nyxchat.domain.gcall

import kotlinx.coroutines.flow.Flow

/**
 * Where the people of a group sit in its call (`docs/protocols/group-calls.md`, "Seats"): the main device under its account's root
 * DID in that group, every other device under its own device DID. Only the signed device lists say which DID is whose.
 */
interface GroupCallSeats {
    /** The DID this device sits under in a call of a group where our root is [root]; null on a linked device that has none under it yet, or none that may write. */
    suspend fun ours(root: String): String?

    /** The DID this device has under [root], whether or not a call may be joined from it now: the seat a call that is on was joined from. */
    suspend fun standing(root: String): String?

    /** The seats the members [roots] may take, as seat DID to root. */
    suspend fun of(roots: List<String>): Map<String, String>

    /** The seats our own account may take under [root], other than [ours]. */
    suspend fun siblings(root: String, ours: String): Set<String>

    /** The identity keys pinned for our seat [ours], by peer DID; emitted again when one of them or a device list changes. */
    fun changes(ours: String): Flow<Map<String, String>>
}

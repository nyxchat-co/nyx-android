package com.nyx.nyxchat.domain.rebind

/**
 * The device lists of a root that moves to a new DID with `did-rebind` (protocol 7.6, "Losing the main device"): the old
 * root's list ends with it, and the contacts get a list signed under the new root in the same frame.
 */
interface RebindLists {

    /** The list signed under [new] for the linked devices of [old], the same one on every call; null when the account has no linked device there. */
    suspend fun listFor(old: String, new: String): ByteArray?

    /** The chat moved from [old] to [new]: the devices follow, the old list is retired and the linked devices are told. */
    suspend fun moved(old: String, new: String)

    /** The rebind to [new] was given up: the list signed for it goes. */
    suspend fun dropped(new: String)

    object None : RebindLists {
        override suspend fun listFor(old: String, new: String): ByteArray? = null
        override suspend fun moved(old: String, new: String) = Unit
        override suspend fun dropped(new: String) = Unit
    }
}

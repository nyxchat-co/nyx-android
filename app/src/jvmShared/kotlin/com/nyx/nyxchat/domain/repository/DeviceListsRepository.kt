package com.nyx.nyxchat.domain.repository

import com.nyx.nyxchat.domain.devices.DevicesFrame
import com.nyx.nyxchat.domain.devices.SpareFrame

/** What the inbound `devices` and `spare` frames change: the lists of our contacts' devices and the bundles they park with us. */
interface DeviceListsRepository {

    /**
     * Applies the list of a `devices` row that the root [root] sent in a conversation where we speak as [ourDid]: its devices
     * are pinned, the ones it drops are retired, and a session is started to each device its bundles name.
     *
     * @return false when the list was refused or is not newer than the one we hold
     */
    suspend fun applyRow(ourDid: String, root: String, frame: DevicesFrame): Boolean

    /** Keeps the bundle [spare] that the device [ownerDid] parked for [ourDid], in place of the one before it. */
    suspend fun keepSpare(ourDid: String, ownerDid: String, spare: SpareFrame)

    /**
     * The root [oldRoot] moved to [newRoot] with `did-rebind`, and [list] is the list signed under [newRoot] that came with it,
     * if any. The list of [oldRoot] is retired and its devices follow [newRoot]; those that the list does not name, all of
     * them when there is none or it is refused, are retired for good.
     */
    suspend fun applyRebound(ourDid: String, oldRoot: String, newRoot: String, list: ByteArray?)

    /**
     * The root [root] showed another ratchet identity key in an `init` that [ourDid] accepted, which starts a new list generation
     * (protocol 7.6): its stored list, version and spares are forgotten and [list], the `devices` member of that `init`, is applied
     * in their place, with no version to exceed. The devices of the old list that [list] does not name are retired; with no
     * [list], or one that is refused, the root has no linked device. Runs in the transaction of the key swap.
     */
    suspend fun startGeneration(ourDid: String, root: String, list: ByteArray?)
}

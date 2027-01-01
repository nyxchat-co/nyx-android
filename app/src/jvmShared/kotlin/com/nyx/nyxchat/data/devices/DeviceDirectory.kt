package com.nyx.nyxchat.data.devices

import com.nyx.nyxchat.data.local.database.dao.CLOSED_DEVICE_SCOPE
import com.nyx.nyxchat.data.local.database.dao.DeviceDao
import com.nyx.nyxchat.data.local.database.entity.SpareInEntity
import com.nyx.nyxchat.data.local.database.entity.SyncRevEntity
import com.nyx.nyxchat.domain.devices.PeerDevices
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Where a DID stands among the devices of an account. Everything above the wire names the root, the
 * DID a peer pinned: a device DID is mapped back to it on the way in, and a root is mapped to the
 * DID this device speaks as on the way out. An account of one device has no row here, so every
 * answer is the DID asked about.
 */
@Singleton
class DeviceDirectory @Inject constructor(
    private val dao: DeviceDao,
) : PeerDevices {

    override suspend fun fanOut(roots: List<String>): Map<String, String> {
        val linked = roots.chunked(ROOTS_PER_QUERY).flatMap { dao.linkedDevicesOfAll(it) }.groupBy { it.rootDid }
        val all = LinkedHashMap<String, String>()
        val asked = roots.toHashSet()
        for (root in roots) {
            all.putIfAbsent(root, root)
            // A list can name another account's root as its device: that root stays itself
            linked[root]?.forEach { if (it.deviceDid !in asked && !isClosed(it.deviceDid)) all.putIfAbsent(it.deviceDid, root) }
        }
        return all
    }

    /** The root of the device DID [did], or [did] itself when it is a root or names no live device. */
    override suspend fun rootOf(did: String): String = dao.getDevice(did)?.takeIf { it.retiredAt == null && !isClosed(did) }?.rootDid ?: did

    /** The linked devices of [root] that are neither retired nor closed, by DID. The root itself is not among them. */
    override suspend fun linkedOf(root: String): List<String> = dao.linkedDevicesOf(root).map { it.deviceDid }.filterNot { isClosed(it) }

    override suspend fun closed(did: String) {
        val device = dao.getDevice(did) ?: return
        // A peer's only: our own devices are removed by our own list, and no list of a peer's would clear the mark
        if (device.thisDevice || device.ownerDeviceId != null || device.rootDid == did || dao.getList(device.rootDid)?.own == true) return
        dao.putRev(SyncRevEntity(CLOSED_DEVICE_SCOPE + did, 1))
    }

    /** A list of their root was applied: it says what [dids] are, whatever the mediator said before. */
    suspend fun listed(dids: Collection<String>) = dids.forEach { dao.dropRev(CLOSED_DEVICE_SCOPE + it) }

    private suspend fun isClosed(did: String): Boolean = dao.revOf(CLOSED_DEVICE_SCOPE + did) != null

    override suspend fun rootNaming(did: String): String? {
        if (isMain()) return null
        val root = dao.thisDeviceRootOf(did) ?: return null
        val list = ownList(root) ?: return null
        // From then on the main device holds the DID
        return root.takeIf { did in DeviceListBlob.devicesOf(list) }
    }

    /** The DID this device speaks as for our [root]: its own device DID on a linked device, [root] on the main one. */
    override suspend fun ourDeviceDid(root: String): String = dao.thisDeviceOf(root) ?: root

    /**
     * [ourDeviceDid] for what is asked of the mediator or paid for: null where this device speaks as nothing, which is a root a
     * linked device has no DID under. A DID this device made itself stays.
     */
    suspend fun speakingDid(did: String): String? = dao.thisDeviceOf(did) ?: did.takeIf { dao.isMain() || dao.thisDeviceRootOf(did) != null }

    /** Whether this device is the account's main device: no other device of the account holds that role. */
    suspend fun isMain(): Boolean = dao.isMain()

    /** Whether [did] was a device of its root that a newer list dropped, or one the mediator answered as closed. */
    suspend fun isRetired(did: String): Boolean = dao.getDevice(did)?.retiredAt != null || isClosed(did)

    /**
     * The tag of the list we hold for the peer [root], the `dl` of a message to it, or null when we hold none. Null too while
     * a device of it stands as closed: a message with no tag makes its root send the list again, which says whether it is.
     */
    suspend fun listTag(root: String): String? {
        val tag = dao.getList(root)?.takeIf { !it.own }?.tag ?: return null
        return tag.takeUnless { anyClosed(root) }
    }

    /** Whether the mediator has called a device of [root] closed and no list of the root has said otherwise since. */
    suspend fun anyClosed(root: String): Boolean = dao.linkedDevicesOf(root).any { isClosed(it.deviceDid) }

    /** The signed list this account holds for our own [root], or null when it has none. */
    suspend fun ownList(root: String): ByteArray? = dao.getList(root)?.takeIf { it.own }?.blob

    /** [ownList] while the account has a linked device, else null: what an `init` carries, so an account of one device sends nothing extra. */
    suspend fun announcedList(root: String): ByteArray? = if (dao.linkedDevicesOf(root).isEmpty()) null else ownList(root)

    /** The spare bundle [peerDid] parked with our [ourDid], taken out of the store, or null when it parked none. */
    suspend fun takeSpare(ourDid: String, peerDid: String): SpareInEntity? = dao.takeSpareIn(ourDid, peerDid)

    private companion object {
        /** Stays under SQLite's limit on bound variables in one statement. */
        const val ROOTS_PER_QUERY = 500
    }
}

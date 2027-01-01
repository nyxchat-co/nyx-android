package com.nyx.nyxchat.data.devices

import com.nyx.nyxchat.data.diag.DiagLog
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.DeviceDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.entity.DeviceEntity
import com.nyx.nyxchat.data.local.database.entity.DeviceListEntity
import com.nyx.nyxchat.data.local.database.entity.SpareInEntity
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.ratchet.RatchetPeerDirectory
import com.nyx.nyxchat.data.ratchet.RatchetService
import com.nyx.nyxchat.domain.devices.DevicesFrame
import com.nyx.nyxchat.domain.devices.SpareFrame
import com.nyx.nyxchat.domain.model.PeerBundle
import com.nyx.nyxchat.domain.repository.DeviceListsRepository
import com.nyx.nyxchat.domain.storage.StorageClock
import com.nyx.nyxchat.utils.logging.Logger
import uniffi.navia_core.DiagCode
import uniffi.navia_core.DiagKey
import uniffi.navia_core.DidCommException
import uniffi.navia_core.VerifiedDeviceList
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Takes in the signed device lists of our contacts' roots (protocol 7.6), from a `devices` row or in
 * band from the first pre-key message of a linked device.
 *
 * A list is applied only when its root is a peer of ours, its signature verifies under that root's
 * key, its version is higher than the one stored, and every device in it is well formed, used by no
 * other conversation here and not in the root's retired set. Each device's identity key is then
 * pinned from the list, and a device the list no longer names is retired: its sessions are dropped
 * and its DID is never taken again. Nothing is shown and nothing is sent.
 */
@Singleton
class DeviceLists internal constructor(
    private val dao: DeviceDao,
    private val devices: DeviceDirectory,
    private val peers: RatchetPeerDirectory,
    private val ratchet: dagger.Lazy<RatchetService>,
    private val conversationDao: ConversationDao,
    private val groupMemberDao: GroupMemberDao,
    private val transaction: DatabaseTransactionRunner,
    private val verify: suspend (ByteArray, String) -> VerifiedDeviceList,
    private val clock: () -> Long,
    private val peerDevicesChanged: suspend (ourRoot: String, devices: List<String>) -> Unit = { _, _ -> },
    private val peerMoved: suspend (ourRoot: String, newRoot: String) -> Unit = { _, _ -> },
) : DeviceListsRepository {

    @Inject
    constructor(
        dao: DeviceDao,
        devices: DeviceDirectory,
        peers: RatchetPeerDirectory,
        ratchet: dagger.Lazy<RatchetService>,
        conversationDao: ConversationDao,
        groupMemberDao: GroupMemberDao,
        transaction: DatabaseTransactionRunner,
        navia: dagger.Lazy<NaviaManager>,
        clock: StorageClock,
        rings: dagger.Lazy<RingTokens>,
        lists: dagger.Lazy<OwnDeviceLists>,
    ) : this(
        dao,
        devices,
        peers,
        ratchet,
        conversationDao,
        groupMemberDao,
        transaction,
        verify = { blob, root -> navia.get().verifyDeviceListIfOpen(blob, root) },
        clock = clock::nowMillis,
        peerDevicesChanged = { ourRoot, callees -> rings.get().give(ourRoot, callees) },
        peerMoved = { ourRoot, newRoot -> lists.get().giveRingTokensOfMove(ourRoot, listOf(newRoot)) },
    )

    override suspend fun applyRow(ourDid: String, root: String, frame: DevicesFrame): Boolean {
        val list = apply(ourDid, root, frame.list, vouchedBy = null) ?: return false
        for (bundle in frame.bundles) {
            val device = list.devices.firstOrNull { it.did == bundle.owner } ?: continue
            ratchet.get().startOutbound(ourDid, device.did, PeerBundle(device.ik, bundle.otk, bundle.kem, bundle.caps))
        }
        return true
    }

    override suspend fun applyRebound(ourDid: String, oldRoot: String, newRoot: String, list: ByteArray?) {
        transaction {
            dao.deleteList(oldRoot)
            dao.moveDevices(oldRoot, newRoot)
        }
        if (list == null || apply(ourDid, newRoot, list, vouchedBy = null) == null) {
            for (device in dao.linkedDevicesOf(newRoot)) {
                dao.retireDevice(device.deviceDid, clock())
                ratchet.get().forgetPeer(ourDid, device.deviceDid)
            }
        }
        // Behind what the list told: the devices it retired are gone by now
        peerMoved(devices.rootOf(ourDid), newRoot)
    }

    override suspend fun keepSpare(ourDid: String, ownerDid: String, spare: SpareFrame) {
        dao.putSpareIn(SpareInEntity(ourDid, ownerDid, spare.otk, spare.kem, spare.caps, clock()))
    }

    /**
     * Applies the list that the pre-key message [ct] from [peerDid] to [ourDid] carries in band. The root is read from the list and must be a peer of ours, and the message must
     * name the one-time key of the spare that [ourDid] parked with that root and that is still unused: a root
     * signature alone applies no list, and the stolen keys of a root do not include that spare. Reading the spare
     * spends nothing; a pre-key message that opens spends it.
     */
    suspend fun applyInBand(ourDid: String, peerDid: String, ct: ByteArray, blob: ByteArray) {
        val root = DeviceListBlob.rootOf(blob) ?: return
        val parked = dao.getSpareOut(ourDid, root)
        val named = ratchet.get().preKeyOneTimeKey(ct)
        if (parked == null || named == null || !parked.otk.contentEquals(named)) return
        apply(ourDid, root, blob, vouchedBy = peerDid)
    }

    /**
     * A root's `init` brought another ratchet identity key than the pinned one: the lists of the root belong to the old key
     * and are over (protocol 7.6, list generation). Meant to run in the transaction that swaps the key. The stored list and
     * its version, the spare parked with the root and the one held from it are forgotten, and [list], the `devices` member of
     * the `init`, is applied with no version to exceed, leaving out a device that is retired. Every device of the old list
     * that the new one does not name is retired and its sessions are dropped; a device it keeps keeps its sessions. With no
     * [list], or one that does not verify, the root has no linked device.
     */
    override suspend fun startGeneration(ourDid: String, root: String, list: ByteArray?) {
        transaction {
            dao.deleteList(root)
            dao.deleteSpareIn(ourDid, root)
            peers.dropSpare(ourDid, root)
            val verifiedList = list?.let { verified(ourDid, root, it, vouchedBy = null, generation = true) }
            commit(ourDid, root, verifiedList, list, vouchedBy = null)
        }
    }

    private suspend fun apply(ourDid: String, root: String, blob: ByteArray, vouchedBy: String?): VerifiedDeviceList? {
        val list = verified(ourDid, root, blob, vouchedBy, generation = false) ?: return null
        transaction { commit(ourDid, root, list, blob, vouchedBy) }
        return list
    }

    /** The list in [blob] when it may be applied to [root], else null; [generation] lifts the version floor and leaves a retired device out. */
    private suspend fun verified(ourDid: String, root: String, blob: ByteArray, vouchedBy: String?, generation: Boolean): VerifiedDeviceList? {
        if (!peers.isKnownPeer(ourDid, root)) return null
        val verifiedList = try {
            verify(blob, root)
        } catch (e: DidCommException) {
            Logger.d(TAG, "Device list refused: ${e.javaClass.simpleName}")
            DiagLog.event(DiagCode.DEVICE_LIST_REFUSED, DiagKey.REASON to 0)
            return null
        }
        val stored = dao.getList(root)
        if (!generation && stored != null) {
            // The list we hold, sent again by its root itself, is taken when a device of it stands as closed
            val again = vouchedBy == null && verifiedList.version.toLong() == stored.version && devices.anyClosed(root)
            if (verifiedList.version.toLong() <= stored.version && !again) return null
        }
        val retired = dao.retiredOf(root).map { it.deviceDid }.toSet()
        val list = if (generation) verifiedList.copy(devices = verifiedList.devices.filter { it.did !in retired }) else verifiedList
        if (list.devices.any { it.did == root || it.did in retired || usedLocally(it.did) || claimedByAnother(it.did, root, vouchedBy) }) {
            Logger.d(TAG, "Device list refused: a device is not free to take")
            DiagLog.event(DiagCode.DEVICE_LIST_REFUSED, DiagKey.REASON to 1)
            return null
        }
        return list
    }

    /**
     * Stores [list] and retires every linked device of [root] that it does not name, dropping its sessions; with no list the
     * root has no linked device. The ring tokens the list calls for, which only the main device can derive for our linked
     * devices, are queued in the caller's transaction too, since a list that is stored is not taken again.
     */
    private suspend fun commit(ourDid: String, root: String, list: VerifiedDeviceList?, blob: ByteArray?, vouchedBy: String?) {
        val kept = list?.devices?.map { it.did }?.toSet().orEmpty()
        devices.listed(dao.linkedDevicesOf(root).map { it.deviceDid } + kept)
        for (gone in dao.linkedDevicesOf(root).filter { it.deviceDid !in kept }) {
            dao.retireDevice(gone.deviceDid, clock())
            ratchet.get().forgetPeer(ourDid, gone.deviceDid)
        }
        if (list == null || blob == null) return
        for (device in list.devices) {
            val known = dao.getDevice(device.did)
            if (known != null && known.rootDid != root) dao.deleteDevice(device.did)
            dao.putDevice(DeviceEntity(device.did, root, device.ik, provisional = device.did != vouchedBy && (known?.takeIf { it.rootDid == root }?.provisional ?: true)))
            ratchet.get().pinPeerKey(ourDid, device.did, device.ik)
        }
        dao.putList(DeviceListEntity(root, own = false, version = list.version.toLong(), tag = list.tag, blob = blob))
        peerDevicesChanged(devices.rootOf(ourDid), list.devices.map { it.did })
    }

    private suspend fun usedLocally(did: String): Boolean = conversationDao.findAnyConversationCandidates(did).isNotEmpty() || groupMemberDao.findAllRowsByGroupDid(did).isNotEmpty()

    /** Whether [did] belongs to another root: a claim by a `devices` row alone gives way to the device vouching for itself in band. */
    private suspend fun claimedByAnother(did: String, root: String, vouchedBy: String?): Boolean {
        val known = dao.getDevice(did) ?: return false
        return known.rootDid != root && !(known.provisional && known.retiredAt == null && did == vouchedBy)
    }

    private companion object {
        const val TAG = "DEVICE_LISTS"
    }
}

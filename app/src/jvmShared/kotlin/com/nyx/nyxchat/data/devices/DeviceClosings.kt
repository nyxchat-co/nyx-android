package com.nyx.nyxchat.data.devices

import com.nyx.nyxchat.data.local.database.dao.DeviceDao
import com.nyx.nyxchat.data.local.database.entity.DeviceClosingEntity
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.data.local.database.entity.SyncRevEntity
import com.nyx.nyxchat.data.sync.SyncOutbox
import com.nyx.nyxchat.domain.devices.Closer
import com.nyx.nyxchat.domain.devices.ClosingBook
import com.nyx.nyxchat.domain.devices.DeviceKeys
import com.nyx.nyxchat.domain.devices.DidClosings
import com.nyx.nyxchat.domain.devices.HeldClosing
import com.nyx.nyxchat.domain.devices.LinkItems
import com.nyx.nyxchat.domain.repository.MediatorDidRepository
import com.nyx.nyxchat.domain.storage.StorageClock
import javax.inject.Inject
import javax.inject.Singleton

/** What the book of lists asks of the closings before it files a DID of a linked device. */
interface KeyClosings {

    /** Whether [keys] of the linked device [ownDeviceId] may be filed: a device that has given one closing gives one with every DID. */
    suspend fun admits(ownDeviceId: String, keys: DeviceKeys): Boolean

    /** Keeps the closing of [keys], which were filed under [root]; a part of the write that files the DID. */
    suspend fun keep(ownDeviceId: String, root: String, keys: DeviceKeys)

    companion object {
        val None: KeyClosings = object : KeyClosings {
            override suspend fun admits(ownDeviceId: String, keys: DeviceKeys) = true
            override suspend fun keep(ownDeviceId: String, root: String, keys: DeviceKeys) = Unit
        }
    }
}

/**
 * The main device's store of the closings its linked devices signed (protocol 7.6, "Closings of a linked device"). Each is checked
 * against the DID it is given for before it is kept, and a DID this device cannot tell to be that device's is passed over. The main
 * device never signs one of its own.
 */
@Singleton
class DeviceClosings @Inject constructor(
    private val dao: DeviceDao,
    private val closer: Closer,
    private val outbox: dagger.Lazy<SyncOutbox>,
    private val mediator: MediatorDidRepository,
    private val clock: StorageClock,
) : ClosingBook,
    KeyClosings {

    override suspend fun admits(ownDeviceId: String, keys: DeviceKeys): Boolean {
        val closing = keys.close ?: return dao.closingsOf(ownDeviceId).isEmpty()
        return closer.owner(closing) == keys.did
    }

    override suspend fun keep(ownDeviceId: String, root: String, keys: DeviceKeys) {
        dao.putReportedClosing(DeviceClosingEntity(keys.did, ownDeviceId, root, keys.close ?: return, account = false))
    }

    /** The `closings` item of the linked device [from]: its account DID, the link DID of our pair and DIDs that are on our lists. */
    suspend fun take(from: OwnDeviceEntity, given: DidClosings) {
        if (from.main) return
        val held = given.rows.mapNotNull { closing ->
            val did = closer.owner(closing) ?: return@mapNotNull null
            val device = dao.getDevice(did)?.takeIf { it.ownerDeviceId == from.id } ?: return@mapNotNull null
            DeviceClosingEntity(did, from.id, device.rootDid, closing, account = false)
        }
        val link = given.link?.takeIf { closer.owner(it) == from.linkPeerDid }?.let { DeviceClosingEntity(from.linkPeerDid, from.id, from.linkOurDid, it, account = false, link = true) }
        (held + listOfNotNull(link)).forEach { dao.putReportedClosing(it) }
        // Only the holder of a DID's key can sign its closing, so this closes nothing that is not the device's. One for a device, the
        // first it gave, and never of a DID known as a device's or the pair's: its row would keep the socket of that one from it
        val account = given.account?.takeIf { dao.closingsOf(from.id).none { it.account } } ?: return
        val did = closer.owner(account)?.takeIf { it != from.linkPeerDid && dao.getDevice(it) == null } ?: return
        val ours = mediator.getOwnMediatorDid() ?: return
        dao.putClosing(DeviceClosingEntity(did, from.id, ours, account, account = true))
    }

    override suspend fun of(ownDeviceId: String): List<HeldClosing> = dao.closingsOf(ownDeviceId).map { it.toDomain() }

    override suspend fun owed(): List<HeldClosing> = dao.closingsOfOwingDevices().map { it.toDomain() }

    override suspend fun dueAt(dids: List<String>, at: Long) = dao.oweClosings(dids, at)

    override suspend fun ask() {
        val now = clock.nowMillis()
        for (device in dao.ownDevices()) {
            if (device.main || device.name.isBlank()) continue
            val mark = "$ASKED_SCOPE${device.id}"
            if (dao.revOf(mark)?.let { now - it in 0 until ASK_AGAIN_MS } == true) continue
            val held = dao.closingsOf(device.id)
            val dids = held.mapTo(HashSet()) { it.did }
            val complete = held.any { it.account } && device.linkPeerDid in dids && dao.devicesOfOwn(device.id).all { it.deviceDid in dids }
            if (complete) continue
            // Quiet: it waits for a frame to the device or for a connect, and the link pair wakes no phone
            outbox.get().queueQuietFor(device.id, listOf(LinkItems.bare(LinkItems.CLOSINGS_WANT)))
            dao.putRev(SyncRevEntity(mark, now))
        }
    }

    private fun DeviceClosingEntity.toDomain() = HeldClosing(did, ownDeviceId, via, sig, account, owedAt, link)

    private companion object {
        /** In `sync_revs`: when a device was last asked, `closings-asked:<own device id>`. Never exported or sent. */
        const val ASKED_SCOPE = "closings-asked:"
        const val ASK_AGAIN_MS = 24L * 60 * 60 * 1000
    }
}

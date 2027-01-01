package com.nyx.nyxchat.data.devices

import com.nyx.nyxchat.data.diag.DiagLog
import com.nyx.nyxchat.data.local.database.dao.DeviceDao
import com.nyx.nyxchat.data.local.database.dao.GIVES_CLOSINGS_SCOPE
import com.nyx.nyxchat.data.local.database.dao.MAIN_HOLDS_SCOPE
import com.nyx.nyxchat.data.local.database.dao.MOVED_ROOT_SCOPE
import com.nyx.nyxchat.data.local.database.dao.MOVED_ROOT_SCOPE_END
import com.nyx.nyxchat.data.local.database.dao.NEW_CHAT_SCOPE
import com.nyx.nyxchat.data.local.database.entity.DeviceEntity
import com.nyx.nyxchat.data.local.database.entity.DeviceListEntity
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.data.local.database.entity.PendingUnlinkEntity
import com.nyx.nyxchat.data.local.database.entity.SyncRevEntity
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.ratchet.RatchetService
import com.nyx.nyxchat.data.sync.SyncOutbox
import com.nyx.nyxchat.domain.devices.DeviceBook
import com.nyx.nyxchat.domain.devices.DeviceWithdrawal
import com.nyx.nyxchat.domain.devices.ListBlob
import com.nyx.nyxchat.domain.devices.MailboxWaits
import com.nyx.nyxchat.domain.devices.OwnDevice
import com.nyx.nyxchat.domain.devices.RootChat
import com.nyx.nyxchat.domain.devices.RootChats
import com.nyx.nyxchat.domain.devices.SpareSessions
import com.nyx.nyxchat.domain.devices.SyncQueue
import com.nyx.nyxchat.domain.model.PeerBundle
import com.nyx.nyxchat.domain.sync.SyncItem
import uniffi.navia_core.DiagCode
import uniffi.navia_core.DiagKey
import javax.inject.Inject
import javax.inject.Singleton

fun OwnDeviceEntity.toDomain() = OwnDevice(id, name, platform, main, linkOurDid, linkPeerDid)

private fun OwnDevice.toEntity() = OwnDeviceEntity(id, name, platform, main, linkOurDid, linkPeerDid)

/** The [DeviceBook] over the device tables. */
@Singleton
class RoomDeviceBook @Inject constructor(
    private val dao: DeviceDao,
    private val transaction: DatabaseTransactionRunner,
    private val waits: MailboxWaits = MailboxWaits.None,
) : DeviceBook {

    override suspend fun ownDevices() = dao.ownDevices().map { it.toDomain() }

    override suspend fun ownDeviceById(id: String) = dao.ownDeviceById(id)?.toDomain()

    override suspend fun ownDeviceByPeerLink(linkPeerDid: String) = dao.ownDeviceByPeerLink(linkPeerDid)?.toDomain()

    override suspend fun pendingJoinOn(linkOurDid: String) = dao.pendingJoinOn(linkOurDid)?.toDomain()

    override suspend fun putOwnDevice(device: OwnDevice) {
        dao.putOwnDevice(device.toEntity())
        DiagLog.event(DiagCode.DEVICE_LINK, DiagKey.OUTCOME to 0)
    }

    override suspend fun deleteOwnDevice(id: String) {
        dao.deleteOwnDevice(id)
        dao.dropRev("$GIVES_CLOSINGS_SCOPE$id")
        dao.dropHeldKeysOf(id)
        // With no other device left, nothing will report a DID for a root that moved
        if (dao.ownDevices().isEmpty()) dao.dropScopesBetween(MOVED_ROOT_SCOPE, MOVED_ROOT_SCOPE_END)
    }

    override suspend fun nameOwnDevice(id: String, name: String, platform: String) = dao.nameOwnDevice(id, name, platform) > 0

    override suspend fun noteGivesClosings(id: String) = dao.putRev(SyncRevEntity("$GIVES_CLOSINGS_SCOPE$id", 1))

    override suspend fun isListed(ownDeviceId: String) = dao.devicesOfOwn(ownDeviceId).isNotEmpty()

    override suspend fun owedUnlinks() = dao.pendingUnlinks().map {
        OwnDevice(it.ownDeviceId.removePrefix(LEFT_MAIN), "", "", main = it.ownDeviceId.startsWith(LEFT_MAIN), it.linkOurDid, it.linkPeerDid)
    }

    override suspend fun oweUnlink(device: OwnDevice) = dao.putPendingUnlink(PendingUnlinkEntity(owedId(device), device.linkOurDid, device.linkPeerDid))

    override suspend fun settleUnlink(device: OwnDevice) {
        dao.deletePendingUnlink(owedId(device))
    }

    override suspend fun forgetSettings() = dao.dropRev(SyncOutbox.SETTINGS_SCOPE)

    private fun owedId(device: OwnDevice) = if (device.main) LEFT_MAIN + device.id else device.id

    override suspend fun isMain(): Boolean = dao.isMain()

    override suspend fun isThisDeviceListed(): Boolean = dao.thisDevices().any { device ->
        dao.getList(device.rootDid)?.takeIf { it.own }?.let { device.deviceDid in ListBlob.devicesOf(it.blob) } == true
    }

    override suspend fun thisDeviceRoots(): Set<String> = dao.thisDevices().map { it.rootDid }.toSet()

    override suspend fun thisDeviceDid(root: String): String? = dao.thisDeviceOf(root)

    override suspend fun putThisDevice(did: String, root: String, ik: ByteArray?, report: suspend () -> Unit) = transaction {
        dao.putDevice(DeviceEntity(did, root, ik, thisDevice = true))
        report()
    }

    override suspend fun dropThisDevice(did: String) {
        dao.deleteDevice(did)
    }

    override suspend fun holdNewMailbox(did: String) = waits.made(did)

    override suspend fun forgetNew(conversationId: String) = dao.dropRev("$NEW_CHAT_SCOPE$conversationId")

    override suspend fun isNamedHere(root: String): Boolean {
        val did = dao.thisDeviceOf(root) ?: return false
        val list = dao.getList(root)?.takeIf { it.own } ?: return false
        return did in DeviceListBlob.devicesOf(list.blob)
    }

    override suspend fun forgetDroppedDid(root: String, version: Long, blob: ByteArray): String? = transaction {
        val did = dao.thisDeviceOf(root) ?: return@transaction null
        val held = dao.getList(root)?.takeIf { it.own && version > it.version } ?: return@transaction null
        if (did !in DeviceListBlob.devicesOf(held.blob) || did in DeviceListBlob.devicesOf(blob)) return@transaction null
        dao.deleteDevice(did)
        did
    }

    override suspend fun mainHoldsUnmoved() = dao.revOf(MAIN_HOLDS_SCOPE) != null

    override suspend fun unnamedMailboxes(): List<String> = dao.unnamedChatMailboxes()

    override suspend fun putOwnList(root: String, version: Long, tag: String, blob: ByteArray) {
        // Before the list is kept, from which the chat is read as set up
        dao.thisDeviceOf(root)?.takeIf { it in DeviceListBlob.devicesOf(blob) }?.let { waits.listed(it) }
        dao.putList(DeviceListEntity(root, own = true, version = version, tag = tag, blob = blob))
    }

    private companion object {
        /** Marks the row of a main device this one left; every other row is a device that was removed. */
        const val LEFT_MAIN = "main:"
    }
}

/** The [SyncQueue] over the sync outbox. */
@Singleton
class OutboxSyncQueue @Inject constructor(private val outbox: SyncOutbox) : SyncQueue {

    override suspend fun queue(item: SyncItem) = outbox.queue(item)

    override suspend fun queueQuiet(item: SyncItem) = outbox.queueQuiet(item)

    override suspend fun flush() = outbox.flushLinking()

    override suspend fun releaseReports(did: String) = outbox.releaseReports(did)

    override suspend fun sendAsked() = outbox.sendAsked()

    override suspend fun queueFor(ownDeviceId: String, items: List<SyncItem>): Boolean = outbox.queueFor(ownDeviceId, items)

    override suspend fun queueForPerson(ownDeviceId: String, items: List<SyncItem>, onQueued: () -> Unit): Boolean = outbox.queueForByPerson(ownDeviceId, items, onQueued)

    override suspend fun snapshotBegins(ownDeviceId: String) = outbox.snapshotBegins(ownDeviceId)

    override suspend fun nothingOwedTo(ownDeviceId: String) = outbox.nothingOwedTo(ownDeviceId)

    override suspend fun owedTo(ownDeviceId: String) = outbox.owedTo(ownDeviceId)
}

@Singleton
class OwnRootChats @Inject constructor(private val roots: OwnRoots, private val devices: DeviceDao) : RootChats {

    override suspend fun all(): List<RootChat> {
        val new = devices.newChats().toSet()
        return roots.all().map { RootChat(it.root, it.conversationId, it.peers, isNew = it.conversationId in new) }
    }

    override suspend fun isListed(root: String) = roots.of(root) != null
}

@Singleton
class ListsDeviceWithdrawal @Inject constructor(
    private val lists: dagger.Lazy<OwnDeviceLists>,
    private val transaction: dagger.Lazy<DatabaseTransactionRunner>,
) : DeviceWithdrawal {

    override suspend fun withdraw(ownDeviceId: String, atOnce: Boolean) = lists.get().withdraw(ownDeviceId, atOnce)

    override suspend fun inOneWrite(write: suspend () -> Unit) = transaction.get()(write)

    override suspend fun sendWithdrawn() = lists.get().sendWithdrawn()
}

@Singleton
class RatchetSpareSessions @Inject constructor(private val ratchet: dagger.Lazy<RatchetService>) : SpareSessions {

    override suspend fun start(ourDid: String, peerDid: String, bundle: PeerBundle) {
        // The spare came on the link pair: a chat of a mailbox that wrote at once would be tied to the pair in time
        ratchet.get().startOutbound(ourDid, peerDid, bundle, quiet = true)
    }
}

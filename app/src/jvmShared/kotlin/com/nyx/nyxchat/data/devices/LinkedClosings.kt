package com.nyx.nyxchat.data.devices

import com.nyx.nyxchat.data.local.database.dao.DeviceDao
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.domain.devices.Closer
import com.nyx.nyxchat.domain.devices.DidClosings
import com.nyx.nyxchat.domain.devices.LinkItems
import com.nyx.nyxchat.domain.devices.SyncQueue
import com.nyx.nyxchat.domain.repository.MediatorDidRepository
import com.nyx.nyxchat.domain.sync.SyncItem
import com.nyx.nyxchat.domain.sync.SyncWire
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * A linked device's answer to `closings-want` (protocol 7.7): the closing of its account DID, of its link DID of this pair and of
 * every DID it minted under a root. It only queues, so the answer leaves behind another frame or at the next connect, and at
 * Maximum on the rules of a report of this device's keys.
 */
@Singleton
class LinkedClosings @Inject constructor(
    private val dao: DeviceDao,
    private val mediatorDids: dagger.Lazy<MediatorDidRepository>,
    private val closer: Closer,
    private val outbox: dagger.Lazy<SyncQueue>,
) {
    suspend fun answer(from: OwnDeviceEntity) {
        if (!from.main) return
        // Before the answer: once the main device holds a closing of ours it refuses a report without one
        closeWaitingReports(from.id)
        // An answer that still waits is enough: a DID minted since it was made is asked for again
        if (dao.waitingSyncItem(from.id, LinkItems.CLOSINGS, "") != null) return
        val account = mediatorDids.get().getOwnMediatorDid()?.let { closer.sign(it) }
        val link = closer.sign(from.linkOurDid)
        val rows = dao.thisDevices().map { it.deviceDid }.distinct().mapNotNull { closer.sign(it) }
        for (part in rows.chunked(LinkItems.MAX_CLOSINGS).ifEmpty { listOf(emptyList()) }) {
            outbox.get().queueQuiet(LinkItems.closings(DidClosings(account, link, part)))
        }
    }

    /** A report that waits since before this version carries no closing; it is given one where it is queued. */
    private suspend fun closeWaitingReports(ownDeviceId: String) {
        for (row in dao.syncItemsOf(ownDeviceId)) {
            if (LinkItems.DEVICE_KEYS !in row.item) continue
            val report = (SyncWire.parseItem(row.item) as? SyncItem.Other)?.let(LinkItems::parseDeviceKeys)
            if (report == null || report.close != null) continue
            val closing = closer.sign(report.did) ?: continue
            // The one member is added: what is kept with the row here stays
            dao.rewriteSyncItem(row.id, LinkItems.withClosing(JSONObject(row.item), closing).toString())
        }
    }
}

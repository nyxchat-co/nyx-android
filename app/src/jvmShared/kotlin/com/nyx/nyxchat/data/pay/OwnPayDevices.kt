package com.nyx.nyxchat.data.pay

import com.nyx.nyxchat.data.devices.DeviceDirectory
import com.nyx.nyxchat.data.local.database.dao.DeviceDao
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.sync.SyncOutbox
import com.nyx.nyxchat.domain.pay.PayDevices
import com.nyx.nyxchat.domain.sync.SyncItem
import javax.inject.Inject
import javax.inject.Singleton

/** [PayDevices] over the own-device table and the sync outbox: the tokens go to a linked device over its link pair. */
@Singleton
class OwnPayDevices @Inject constructor(
    private val dao: DeviceDao,
    private val directory: DeviceDirectory,
    private val outbox: dagger.Lazy<SyncOutbox>,
    private val transaction: DatabaseTransactionRunner,
) : PayDevices {
    override suspend fun isMain(): Boolean = directory.isMain()

    override suspend fun linked(): List<String> = dao.ownDevices().filter { !it.main }.map { it.id }

    override suspend fun ourDid(root: String): String = directory.ourDeviceDid(root)

    override suspend fun send(deviceId: String, take: suspend () -> List<SyncItem.Other>) {
        transaction { outbox.get().queueQuietFor(deviceId, take()) }
        outbox.get().flushLinking()
    }
}

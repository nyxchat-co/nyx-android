package com.nyx.nyxchat.data.devices

import com.nyx.nyxchat.data.local.database.dao.DeviceDao
import com.nyx.nyxchat.data.local.database.endOnLock
import com.nyx.nyxchat.domain.devices.AccountDevice
import com.nyx.nyxchat.domain.devices.LinkedDevices
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RoomLinkedDevices @Inject constructor(
    private val dao: DeviceDao,
    private val directory: DeviceDirectory,
) : LinkedDevices {

    override fun observe(): Flow<List<AccountDevice>> = dao.observeOwnDevices().endOnLock().map { rows -> rows.map { AccountDevice(it.id, it.name, it.platform, it.main) } }

    override suspend fun isMain(): Boolean = directory.isMain()
}

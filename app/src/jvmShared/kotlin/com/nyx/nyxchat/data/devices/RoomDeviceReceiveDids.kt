package com.nyx.nyxchat.data.devices

import com.nyx.nyxchat.data.local.database.dao.DeviceDao
import com.nyx.nyxchat.domain.devices.DeviceReceiveDids
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RoomDeviceReceiveDids @Inject constructor(
    private val dao: DeviceDao,
) : DeviceReceiveDids {

    override suspend fun linkDids(): List<String> = (dao.ownDevices().map { it.linkOurDid } + dao.pendingUnlinks().map { it.linkOurDid }).filter { it.isNotBlank() }

    override suspend fun speakingAs(dids: List<String>): List<String> {
        if (dao.isMain()) return dids
        val own = dao.thisDevices().associate { it.rootDid to it.deviceDid }
        return dids.mapNotNull { own[it] }
    }
}

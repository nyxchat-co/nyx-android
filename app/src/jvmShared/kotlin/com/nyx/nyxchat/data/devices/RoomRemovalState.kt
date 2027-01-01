package com.nyx.nyxchat.data.devices

import com.nyx.nyxchat.data.local.database.dao.DeviceDao
import com.nyx.nyxchat.data.local.database.dao.MessageControlOutboxDao
import com.nyx.nyxchat.data.local.database.endOnLock
import com.nyx.nyxchat.domain.devices.RemovalState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/** [RemovalState] from the device tables and the control outbox. */
@Singleton
class RoomRemovalState @Inject constructor(
    private val dao: DeviceDao,
    private val controlDao: MessageControlOutboxDao,
    private val directory: DeviceDirectory,
) : RemovalState {

    override fun observeUncuttable(): Flow<Set<String>> = combine(dao.observeOwnDevices().endOnLock(), dao.observeClosingOwners().endOnLock()) { own, closing ->
        // A device scanned and not answered yet has had no turn to give one
        own.filter { !it.main && it.name.isNotBlank() }.mapTo(HashSet()) { it.id } - closing.toHashSet()
    }.distinctUntilChanged()

    // A contact's own linked devices are that contact
    override fun observeUntold(): Flow<Int> = controlDao.observeRemovalOwed().endOnLock()
        .map { rows -> rows.mapTo(HashSet()) { it.conversationId to directory.rootOf(it.recipientDid) }.size }
        .distinctUntilChanged()
}

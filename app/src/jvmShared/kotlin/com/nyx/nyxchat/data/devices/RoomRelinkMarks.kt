package com.nyx.nyxchat.data.devices

import com.nyx.nyxchat.data.local.database.dao.DeviceDao
import com.nyx.nyxchat.data.local.database.entity.SyncRevEntity
import com.nyx.nyxchat.domain.devices.RelinkMarks
import javax.inject.Inject
import javax.inject.Singleton

/** [RelinkMarks] in `sync_revs`, a row for each device under a prefix of its own. */
@Singleton
class RoomRelinkMarks @Inject constructor(private val dao: dagger.Lazy<DeviceDao>) : RelinkMarks {

    override suspend fun owed(): Set<String> = under(OWED)

    override suspend fun owe(ownDeviceIds: List<String>) = ownDeviceIds.forEach { dao.get().putRev(SyncRevEntity("$OWED:$it", 1)) }

    // `!` sorts before every character of an id: the range is this one row, not those of ids that begin with it
    override suspend fun settle(ownDeviceId: String) = dao.get().dropScopesBetween("$OWED:$ownDeviceId", "$OWED:$ownDeviceId!")

    override suspend fun dropOwed() = dao.get().dropScopesBetween("$OWED:", "$OWED;")

    override suspend fun kept(): Set<String> = under(KEPT)

    override suspend fun keep(ownDeviceIds: List<String>) = ownDeviceIds.forEach { dao.get().putRev(SyncRevEntity("$KEPT:$it", 1)) }

    // `;` is the character after `:`, so the range is the prefix and nothing else
    private suspend fun under(prefix: String) = dao.get().revsBetween("$prefix:", "$prefix;").map { it.scope.removePrefix("$prefix:") }.toSet()

    private companion object {
        const val OWED = "relink-owed"
        const val KEPT = "relink-kept"
    }
}

package com.nyx.nyxchat.data.gcall

import com.nyx.nyxchat.data.local.database.dao.GroupCallDao
import com.nyx.nyxchat.data.local.database.dao.GroupRingKeyDao
import com.nyx.nyxchat.data.local.database.endOnLock
import com.nyx.nyxchat.data.local.database.entity.GroupCallEntity
import com.nyx.nyxchat.domain.gcall.GroupCall
import com.nyx.nyxchat.domain.gcall.GroupCallMedia
import com.nyx.nyxchat.domain.gcall.GroupCallRepository
import com.nyx.nyxchat.domain.gcall.GroupCallStart
import com.nyx.nyxchat.domain.gcall.GroupCallStatus
import com.nyx.nyxchat.domain.gcall.GroupRingKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/** [GroupCallRepository] over Room; the DAO is lazy, so building it opens no database. */
@Singleton
class GroupCallRepositoryImpl @Inject constructor(
    private val dao: dagger.Lazy<GroupCallDao>,
    private val ringKeys: dagger.Lazy<GroupRingKeyDao>,
) : GroupCallRepository {

    override suspend fun record(start: GroupCallStart, starterDid: String, receivedAtMs: Long, startedAtMs: Long, ownStart: Boolean): GroupCall? {
        val row = GroupCallEntity(
            callId = start.callId,
            groupId = start.groupId,
            starterDid = starterDid,
            media = start.media.name,
            status = GroupCallStatus.LIVE.name,
            secret = start.secret.copyOf(),
            startedAt = startedAtMs,
            receivedAt = receivedAtMs,
            ownStart = ownStart,
        )
        return if (dao.get().insert(row) == -1L) null else domainOf(row)
    }

    override suspend fun get(callId: String): GroupCall? = dao.get().get(callId)?.let(::domainOf)

    override suspend fun hasLaterLive(groupId: String, callId: String, sinceMs: Long): Boolean = dao.get().hasLaterLive(groupId, callId, sinceMs)

    override fun observeFor(groupId: String): Flow<List<GroupCall>> = dao.get().observeFor(groupId).endOnLock().map { rows -> rows.mapNotNull(::domainOf) }

    override suspend fun end(callId: String, atMs: Long) = dao.get().end(callId, atMs)

    override suspend fun markJoined(callId: String, atMs: Long) = dao.get().markJoined(callId, atMs)

    override suspend fun storeRingKey(groupId: String, did: String, key: GroupRingKey, latest: Long) {
        ringKeys.get().prune(groupId)
        // One cut down to `latest` stands over another cut to the same millisecond too
        ringKeys.get().forgetAhead(groupId, did, if (key.n >= latest) latest - 1 else latest)
        ringKeys.get().store(groupId, did, key.key, minOf(key.n, latest))
    }

    override suspend fun ringKeyOf(groupId: String, did: String): ByteArray? = ringKeys.get().keyOf(groupId, did)

    override suspend fun expire(beforeMs: Long, nowMs: Long) = dao.get().expire(beforeMs, nowMs)

    private fun domainOf(row: GroupCallEntity): GroupCall? {
        val media = GroupCallMedia.entries.firstOrNull { it.name == row.media } ?: return null
        val status = GroupCallStatus.entries.firstOrNull { it.name == row.status } ?: return null
        return GroupCall(
            callId = row.callId,
            groupId = row.groupId,
            starterDid = row.starterDid,
            media = media,
            status = status,
            secret = row.secret,
            startedAtMs = row.startedAt,
            receivedAtMs = row.receivedAt,
            endedAtMs = row.endedAt,
            ownStart = row.ownStart,
            joinedAtMs = row.joinedAt,
        )
    }
}

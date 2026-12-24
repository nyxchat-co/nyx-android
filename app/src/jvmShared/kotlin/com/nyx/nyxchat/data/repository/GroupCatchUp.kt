package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.backup.RestoredHistory
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.dao.GroupRemoveOutboxDao
import com.nyx.nyxchat.data.local.database.dao.GroupRosterOutboxDao
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.entity.GroupRemoveOutboxEntity
import com.nyx.nyxchat.data.local.database.entity.GroupRosterOutboxEntity
import com.nyx.nyxchat.data.local.preferences.AutoDownloadPreferences
import com.nyx.nyxchat.data.repository.GroupRepositoryImpl.Companion.GROUP_FLOW_TAG
import com.nyx.nyxchat.domain.group.GroupCatchUpSchedule
import com.nyx.nyxchat.domain.model.GroupMemberLeftReason
import com.nyx.nyxchat.domain.storage.StorageClock
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.onSubscription
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random

/**
 * Brings a member who comes back after a long absence up to date (`docs/protocols/groups.md`,
 * "A member who was away").
 *
 * The mediator keeps a frame for 30 days, so a member away for longer has lost the rosters, leaves and
 * removals of the meantime. The first frame a session opens after such a silence is the sign, and what is
 * owed is queued in the transaction that opens it, so it is queued once per absence: the roster, and from
 * the group's creator the removals and leaves as well. Every member may see the same frame, so few of a
 * large group answer, each at a random moment.
 *
 * A roster goes to current members only, and this device may itself have missed a removal. So only a
 * device that cannot have answers: one that joined after its own last absence or restore, or the creator,
 * who made every removal, unless a restore took them back.
 */
@Singleton
class GroupCatchUp @Inject constructor(
    private val members: GroupMemberDao,
    private val rosterOutbox: GroupRosterOutboxDao,
    private val removeOutbox: GroupRemoveOutboxDao,
    private val preferences: AutoDownloadPreferences,
    private val history: RestoredHistory,
    private val clock: StorageClock,
) : GroupCatchUpSchedule {
    internal var random: Random = Random.Default

    private val queued = MutableSharedFlow<Long>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    override fun due(): Flow<Long> = queued.onSubscription {
        seenNow()
        (rosterOutbox.getAllQueued().map { it.queuedAt } + removeOutbox.getAllQueued().map { it.queuedAt }).distinct().filter { isForLater(it, clock.nowMillis()) }.sorted().forEach { emit(it) }
    }

    /**
     * A frame of [memberDid] to [ourDid] opened, the first one since [previousAt]. Runs in the ratchet's
     * transaction.
     */
    suspend fun heard(ourDid: String, memberDid: String, previousAt: Long) {
        val groupId = members.findGroupIdByOurDid(ourDid) ?: return
        val rows = members.getAllRowsForGroup(groupId)
        val ours = rows.firstOrNull { it.isSelf } ?: return
        if (rows.none { it.groupDid == memberDid && it.isCurrentPeer() }) return
        val creator = ours.adminDid == ours.groupDid
        val presence = seenNow()
        if (ours.addedAt < presence.completeSince && (!creator || history.get() != null)) return
        // The silence is our own: we were away ourselves
        if (previousAt < presence.backSince) return

        // The frame may have waited for us as long as the mediator keeps one, so its sender may have left that much earlier
        val since = previousAt - AppConstants.Group.CATCH_UP_ABSENCE_MS
        val peers = rows.filter { !it.isSelf && it.groupDid != memberDid }
        val gone = peers.filter { it.leftAt != null && it.leftAt >= since }
        if (gone.isEmpty() && peers.none { it.leftAt == null && it.addedAt >= since }) return
        if (!creator && random.nextDouble() * peers.count { it.leftAt == null } >= AppConstants.Group.CATCH_UP_HELPERS) return

        val at = clock.nowMillis() + random.nextLong(AppConstants.Group.CATCH_UP_MIN_DELAY_MS, AppConstants.Group.CATCH_UP_MAX_DELAY_MS)
        rosterOutbox.enqueueIfAbsent(GroupRosterOutboxEntity(groupId = groupId, recipientDid = memberDid, queuedAt = at))
        if (creator) {
            removeOutbox.enqueue(
                gone.filter { it.leftReason != GroupMemberLeftReason.MOVED.name }.map {
                    GroupRemoveOutboxEntity(groupId = groupId, removedDid = it.groupDid, recipientDid = memberDid, ourGroupDid = ours.groupDid, queuedAt = at)
                },
            )
        }
        queued.tryEmit(at)
        Logger.i(GROUP_FLOW_TAG, "A group member is back after a long absence; its member list is queued")
    }

    private fun GroupMemberEntity.isCurrentPeer() = !isSelf && leftAt == null

    /**
     * @property completeSince the time since which this device has missed no frame: the end of its last absence,
     *   or of a restore, whose archive lacks what came after it
     * @property backSince the end of its last absence, 0 when none was seen
     */
    private class Presence(val completeSince: Long, val backSince: Long)

    /**
     * Notes that this device takes its frames now. On the first run of an install that never restored, an
     * absence nobody noted can only have been before the last [AppConstants.Group.CATCH_UP_ABSENCE_MS].
     */
    @Synchronized
    private fun seenNow(): Presence {
        val now = clock.nowMillis()
        val seenAt = preferences.getString(KEY_SEEN_AT)?.toLongOrNull()
        val completeSince = preferences.getString(KEY_COMPLETE_SINCE)?.toLongOrNull()
        if (seenAt != null && completeSince != null && now - seenAt in -SEEN_EVERY_MS until AppConstants.Group.CATCH_UP_ABSENCE_MS) {
            if (now - seenAt >= SEEN_EVERY_MS) preferences.putString(KEY_SEEN_AT, now.toString())
            return Presence(completeSince, preferences.getString(KEY_BACK_SINCE)?.toLongOrNull() ?: 0L)
        }
        val since = if (seenAt == null && history.get() == null) now - AppConstants.Group.CATCH_UP_ABSENCE_MS else now
        val backSince = if (seenAt == null) 0L else now
        preferences.putString(KEY_COMPLETE_SINCE, since.toString())
        preferences.putString(KEY_BACK_SINCE, backSince.toString())
        preferences.putString(KEY_SEEN_AT, now.toString())
        return Presence(since, backSince)
    }

    internal companion object {
        const val KEY_SEEN_AT = "group_frames_seen_at"
        const val KEY_COMPLETE_SINCE = "group_frames_complete_since"
        const val KEY_BACK_SINCE = "group_frames_back_since"
        const val SEEN_EVERY_MS = 60L * 60 * 1000

        /** Whether an outbox row queued at [queuedAt] waits for its time. A time further ahead than this queues is a clock that was set back, and holds nothing. */
        fun isForLater(queuedAt: Long, now: Long): Boolean = queuedAt - now in 1..AppConstants.Group.CATCH_UP_MAX_DELAY_MS
    }
}

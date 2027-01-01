package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.backup.RestoredHistory
import com.nyx.nyxchat.data.local.database.dao.GroupLeaveOutboxDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.dao.GroupRemoveOutboxDao
import com.nyx.nyxchat.data.local.database.dao.GroupRosterOutboxDao
import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.data.local.database.entity.GroupRemoveOutboxEntity
import com.nyx.nyxchat.data.local.database.entity.GroupRosterOutboxEntity
import com.nyx.nyxchat.data.local.preferences.AutoDownloadPreferences
import com.nyx.nyxchat.data.repository.GroupRepositoryImpl.Companion.GROUP_FLOW_TAG
import com.nyx.nyxchat.domain.group.GroupCatchUpSchedule
import com.nyx.nyxchat.domain.storage.StorageClock
import com.nyx.nyxchat.utils.logging.Logger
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
 * owed is queued in the transaction that opens it: the roster when somebody joined, and from the group's
 * admin a removal for each member who is gone ([takeOurRemovals]). Every member may see the same frame, so few of a large
 * group answer with the roster, each at a random moment.
 *
 * A member who only reads sends nothing, receipts included, so its silence looks the same as an absence and
 * nothing on this device tells them apart. Such a member is therefore told only what it can have missed,
 * the changes between its last message and what the mediator still holds, and told it once.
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
    private val leaveOutbox: GroupLeaveOutboxDao,
    private val messages: MessageDao,
    private val preferences: AutoDownloadPreferences,
    private val history: RestoredHistory,
    private val clock: StorageClock,
) : GroupCatchUpSchedule {
    internal var random: Random = Random.Default

    private val queued = MutableSharedFlow<Long>(extraBufferCapacity = Int.MAX_VALUE)

    override fun due(): Flow<Long> = queued.onSubscription {
        seenNow()
        val now = clock.nowMillis()
        val queuedForLater = (rosterOutbox.getAllQueued().map { it.queuedAt } + removeOutbox.getAllQueued().map { it.queuedAt }).filter { isForLater(it, now) }
        (queuedForLater + leaveOutbox.getHeldUntil(now)).distinct().sorted().forEach { emit(it) }
    }

    override fun wakeAt(at: Long) {
        queued.tryEmit(at)
    }

    /**
     * [memberDid] said for the first time that they know us, who speak as [ourDid], as the group's admin. Where the group was
     * handed to us they are owed the removals made in it: they may have joined through a member who had not applied them, and
     * until now nothing said that their app takes a removal from us ([takeOurRemovals]). Runs in the ratchet's transaction.
     */
    suspend fun marked(ourDid: String, memberDid: String) {
        val groupId = members.findGroupIdByOurDid(ourDid) ?: return
        if (!members.wasHandedTo(groupId, ourDid)) return
        val removed = members.getRemovedMemberDids(groupId)
        if (removed.isEmpty()) return
        val at = clock.nowMillis() + random.nextLong(AppConstants.Group.CATCH_UP_MIN_DELAY_MS, AppConstants.Group.CATCH_UP_MAX_DELAY_MS)
        removeOutbox.enqueue(removed.map { GroupRemoveOutboxEntity(groupId = groupId, removedDid = it, recipientDid = memberDid, ourGroupDid = ourDid, queuedAt = at) })
        queued.tryEmit(at)
    }

    /**
     * A frame of [memberDid] to [ourDid] opened, the first one since [previousAt]. Runs in the ratchet's
     * transaction.
     */
    suspend fun heard(ourDid: String, memberDid: String, previousAt: Long) {
        val groupId = members.findGroupIdByOurDid(ourDid) ?: return
        val rows = members.getAllRowsForGroup(groupId)
        val ours = rows.firstOrNull { it.isSelf } ?: return
        val member = rows.firstOrNull { it.groupDid == memberDid && !it.isSelf && it.leftAt == null } ?: return
        val creator = (ours.adminDid ?: return) == ours.groupDid
        val presence = seenNow() ?: return
        if (ours.addedAt < presence.completeSince && (!creator || history.get() != null)) return
        // The silence is our own: we were away ourselves
        if (previousAt < presence.backSince) return

        // The member had everything up to its last message. That frame may have waited for us as long as the mediator keeps one
        val earliest = previousAt - AppConstants.Group.CATCH_UP_LOOK_BACK_MS
        val lastSentAt = messages.lastMessageAt(groupId, memberDid)?.coerceIn(earliest, previousAt) ?: earliest
        val missed = maxOf(lastSentAt, member.addedAt) + 1..clock.nowMillis() - AppConstants.Group.CATCH_UP_KEPT_MS

        val peers = rows.filter { !it.isSelf && it.groupDid != memberDid }
        val current = peers.filter { it.leftAt == null }
        // A member who moved is gone when the DID it has now is: the one who is back still knows it by the old one
        val (moved, gone) = peers.filter { it.leftAt != null && it.leftAt in missed }
            .map { row -> row.groupDid to members.currentDidOf(groupId, row.groupDid) }
            .filter { (_, now) -> now != memberDid }
            .partition { (_, now) -> rows.any { it.groupDid == now && it.leftAt == null } }

        val at = clock.nowMillis() + random.nextLong(AppConstants.Group.CATCH_UP_MIN_DELAY_MS, AppConstants.Group.CATCH_UP_MAX_DELAY_MS)
        val rosterOwed = (moved.isNotEmpty() || current.any { it.addedAt in missed }) &&
            (creator || random.nextDouble() * current.size < AppConstants.Group.CATCH_UP_HELPERS)
        if (rosterOwed) rosterOutbox.enqueueIfAbsent(GroupRosterOutboxEntity(groupId = groupId, recipientDid = memberDid, queuedAt = at))
        val tellsRemovals = creator && gone.isNotEmpty() && members.takeOurRemovals(groupId, ours.groupDid, listOf(memberDid)).isNotEmpty()
        if (tellsRemovals) {
            removeOutbox.enqueue(
                gone.map { (did, _) -> GroupRemoveOutboxEntity(groupId = groupId, removedDid = did, recipientDid = memberDid, ourGroupDid = ours.groupDid, queuedAt = at) },
            )
        }
        if (!rosterOwed && !tellsRemovals) return
        queued.tryEmit(at)
        Logger.i(GROUP_FLOW_TAG, "A group member is back after a long absence; what it may have missed is queued")
    }

    override fun isJustBack(): Boolean {
        val backSince = seenNow()?.backSince ?: return false
        return backSince > 0 && clock.nowMillis() - backSince < AppConstants.Group.CATCH_UP_LOOK_BACK_MS
    }

    /**
     * @property completeSince the time since which this device has missed no frame: the end of its last absence,
     *   or of a restore, whose archive lacks what came after it
     * @property backSince the end of its last absence, 0 when none was seen
     */
    private class Presence(val completeSince: Long, val backSince: Long)

    /**
     * Notes that this device takes its frames now. On the first run of an install that never restored, an
     * absence nobody noted can only have been before the last [AppConstants.Group.CATCH_UP_ABSENCE_MS].
     *
     * @return null when the notes cannot be read or kept, and then nothing says that this device missed no removal
     */
    @Synchronized
    private fun seenNow(): Presence? = try {
        val now = clock.nowMillis()
        val seenAt = preferences.getString(KEY_SEEN_AT)?.toLongOrNull()
        val completeSince = preferences.getString(KEY_COMPLETE_SINCE)?.toLongOrNull()
        if (seenAt != null && completeSince != null && now - seenAt in -SEEN_EVERY_MS until AppConstants.Group.CATCH_UP_ABSENCE_MS) {
            if (now - seenAt >= SEEN_EVERY_MS) preferences.putString(KEY_SEEN_AT, now.toString())
            Presence(completeSince, preferences.getString(KEY_BACK_SINCE)?.toLongOrNull() ?: 0L)
        } else {
            val since = if (seenAt == null && history.get() == null) now - AppConstants.Group.CATCH_UP_ABSENCE_MS else now
            val backSince = if (seenAt == null) 0L else now
            preferences.putString(KEY_COMPLETE_SINCE, since.toString())
            preferences.putString(KEY_BACK_SINCE, backSince.toString())
            preferences.putString(KEY_SEEN_AT, now.toString())
            Presence(since, backSince)
        }
    } catch (e: Exception) {
        Logger.w(GROUP_FLOW_TAG, "The notes of this device's presence are not available: ${e.javaClass.simpleName}")
        null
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

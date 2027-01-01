package com.nyx.nyxchat.data.local.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.nyx.nyxchat.data.local.database.entity.GroupLeaveOutboxEntity

/**
 * Data Access Object for the group leave outbox.
 *
 * Each row is one member of a group we left who still has to receive our `group-leave`, written by
 * the leave or by an accept of an invite it cancelled; or, from a DID we are still in the group under,
 * one accepter we refused who is owed a `group-refused`. A row is removed once its frame has been
 * handed to the socket.
 */
@Dao
interface GroupLeaveOutboxDao {

    /**
     * Queue the leave for every row's recipient.
     *
     * IGNORE: a row already queued stays as it is, with its first [GroupLeaveOutboxEntity.queuedAt].
     */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun enqueue(rows: List<GroupLeaveOutboxEntity>)

    /**
     * Every leave still owed for [groupId], oldest first.
     */
    @Query("SELECT * FROM group_leave_outbox WHERE group_id = :groupId ORDER BY queued_at ASC")
    suspend fun getQueued(groupId: String): List<GroupLeaveOutboxEntity>

    /**
     * Every group with at least one leave still owed, the group whose oldest row was queued first
     * leading.
     */
    @Query("SELECT group_id FROM group_leave_outbox GROUP BY group_id ORDER BY MIN(queued_at) ASC")
    suspend fun getGroupsWithQueuedLeave(): List<String>

    /** The times after [now] at which a held leave is free to go. */
    @Query("SELECT DISTINCT not_before FROM group_leave_outbox WHERE not_before > :now")
    suspend fun getHeldUntil(now: Long): List<Long>

    /**
     * Whether a leave is still owed from [ourGroupDid].
     */
    @Query("SELECT COUNT(*) > 0 FROM group_leave_outbox WHERE our_group_did = :ourGroupDid")
    suspend fun hasQueuedFrom(ourGroupDid: String): Boolean

    /**
     * Take one owed leave out of the queue.
     *
     * @return the number of rows removed (0 or 1)
     */
    @Query(
        "DELETE FROM group_leave_outbox " +
            "WHERE group_id = :groupId AND our_group_did = :ourGroupDid AND recipient_did = :recipientDid",
    )
    suspend fun remove(groupId: String, ourGroupDid: String, recipientDid: String): Int

    /** Owes [to] the leaves that were owed to [from]: a member who moved to a new group DID. */
    @Query("UPDATE OR IGNORE group_leave_outbox SET recipient_did = :to WHERE group_id = :groupId AND recipient_did = :from")
    suspend fun retarget(groupId: String, from: String, to: String): Int

    /** Drops the leaves of [ourGroupDid] queued before [cutoff]: the ones no session ever opened for. */
    @Query("DELETE FROM group_leave_outbox WHERE our_group_did = :ourGroupDid AND queued_at < :cutoff")
    suspend fun dropQueuedBefore(ourGroupDid: String, cutoff: Long): Int
}

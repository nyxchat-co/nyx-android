package com.nyx.nyxchat.data.local.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.nyx.nyxchat.data.local.database.entity.GroupRemoveOutboxEntity

/**
 * Data Access Object for the group remove outbox (`docs/protocols/groups.md`, "Leaving and removal").
 *
 * Each row is one member of a group who still has to receive a `group-remove` we sent as the
 * group's creator. Rows are written by the removal, and by a roster that adds a member after it,
 * and removed once that member's frame has been handed to the socket.
 */
@Dao
interface GroupRemoveOutboxDao {

    /**
     * Queue the removal for every row's recipient.
     *
     * IGNORE: a row already queued stays as it is, with its first [GroupRemoveOutboxEntity.queuedAt].
     */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun enqueue(rows: List<GroupRemoveOutboxEntity>)

    @Query("SELECT * FROM group_remove_outbox")
    suspend fun getAllQueued(): List<GroupRemoveOutboxEntity>

    /**
     * Every removal still owed for [groupId], oldest first.
     */
    @Query("SELECT * FROM group_remove_outbox WHERE group_id = :groupId ORDER BY queued_at ASC")
    suspend fun getQueued(groupId: String): List<GroupRemoveOutboxEntity>

    /**
     * Every group with at least one removal still owed, the group whose oldest row was queued
     * first leading.
     */
    @Query("SELECT group_id FROM group_remove_outbox GROUP BY group_id ORDER BY MIN(queued_at) ASC")
    suspend fun getGroupsWithQueuedRemove(): List<String>

    /**
     * Whether a removal is still owed from [ourGroupDid].
     */
    @Query("SELECT COUNT(*) > 0 FROM group_remove_outbox WHERE our_group_did = :ourGroupDid")
    suspend fun hasQueuedFrom(ourGroupDid: String): Boolean

    /**
     * Take one owed removal out of the queue.
     *
     * @return the number of rows removed (0 or 1)
     */
    @Query(
        "DELETE FROM group_remove_outbox " +
            "WHERE group_id = :groupId AND removed_did = :removedDid AND recipient_did = :recipientDid",
    )
    suspend fun remove(groupId: String, removedDid: String, recipientDid: String): Int

    /** Owes [to] the removals that were owed to [from]: a member who moved to a new group DID. */
    @Query("UPDATE OR IGNORE group_remove_outbox SET recipient_did = :to WHERE group_id = :groupId AND recipient_did = :from")
    suspend fun retarget(groupId: String, from: String, to: String): Int

    /** Sends what was owed from [from] from [to] instead: our own group DID moved. */
    @Query("UPDATE group_remove_outbox SET our_group_did = :to WHERE group_id = :groupId AND our_group_did = :from")
    suspend fun reown(groupId: String, from: String, to: String): Int
}

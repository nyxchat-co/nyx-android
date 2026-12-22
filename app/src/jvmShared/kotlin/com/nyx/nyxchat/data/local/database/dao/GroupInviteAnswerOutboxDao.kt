package com.nyx.nyxchat.data.local.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.nyx.nyxchat.data.local.database.entity.GroupInviteAnswerOutboxEntity

/**
 * Data Access Object for the invite answer outbox (`docs/protocols/groups.md`, "Creating and joining").
 *
 * Each row is one invite to a group we are already in whose inviter still has to receive our
 * `group-invite-accept`. Rows are written with the invite, and removed once the frame has been
 * handed to the socket or the answer is no longer owed.
 */
@Dao
interface GroupInviteAnswerOutboxDao {

    /**
     * Queue the answer to one invite.
     *
     * IGNORE: an invite already queued stays as it is, with its first [GroupInviteAnswerOutboxEntity.queuedAt].
     *
     * @return the new row id, or -1 when the invite was already queued
     */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun enqueue(row: GroupInviteAnswerOutboxEntity): Long

    /**
     * Every answer still owed in [groupId], oldest first.
     */
    @Query("SELECT * FROM group_invite_answer_outbox WHERE group_id = :groupId ORDER BY queued_at ASC")
    suspend fun getQueued(groupId: String): List<GroupInviteAnswerOutboxEntity>

    /**
     * Every group with at least one answer still owed, the group whose oldest row was queued first
     * leading.
     */
    @Query("SELECT group_id FROM group_invite_answer_outbox GROUP BY group_id ORDER BY MIN(queued_at) ASC")
    suspend fun getGroupsWithQueuedAnswer(): List<String>

    /**
     * Take the answer to the invite with [nonce] out of [groupId]'s queue.
     *
     * @return the number of rows removed (0 or 1)
     */
    @Query("DELETE FROM group_invite_answer_outbox WHERE group_id = :groupId AND nonce = :nonce")
    suspend fun remove(groupId: String, nonce: String): Int

    /**
     * Drop [groupId]'s whole queue: the group is no longer ACTIVE for us.
     *
     * @return the number of rows removed
     */
    @Query("DELETE FROM group_invite_answer_outbox WHERE group_id = :groupId")
    suspend fun clearGroup(groupId: String): Int
}

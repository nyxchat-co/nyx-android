package com.nyx.nyxchat.data.local.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.nyx.nyxchat.data.local.database.entity.GroupRosterOutboxEntity

/**
 * Data Access Object for the group roster outbox.
 *
 * Each row is one member who still has to receive the group's roster. Rows are written when an
 * accept adds a member and removed once that member's frame has been handed to the socket.
 */
@Dao
interface GroupRosterOutboxDao {

    /**
     * Queue the roster for every row's recipient.
     *
     * REPLACE: re-queuing a recipient who is already waiting refreshes [GroupRosterOutboxEntity.queuedAt]
     * and keeps a single row.
     */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun enqueue(rows: List<GroupRosterOutboxEntity>)

    /** Queues the roster for one member, unless it is queued for them already. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun enqueueIfAbsent(row: GroupRosterOutboxEntity)

    @Query("SELECT * FROM group_roster_outbox")
    suspend fun getAllQueued(): List<GroupRosterOutboxEntity>

    /**
     * Group DIDs of every member still waiting for [groupId]'s roster.
     */
    @Query("SELECT recipient_did FROM group_roster_outbox WHERE group_id = :groupId")
    suspend fun getQueuedRecipients(groupId: String): List<String>

    /**
     * Every group with at least one queued recipient, the group whose oldest row was queued
     * first leading.
     */
    @Query("SELECT group_id FROM group_roster_outbox GROUP BY group_id ORDER BY MIN(queued_at) ASC")
    suspend fun getGroupsWithQueuedRoster(): List<String>

    /**
     * Take one recipient out of [groupId]'s queue.
     *
     * @return the number of rows removed (0 or 1)
     */
    @Query("DELETE FROM group_roster_outbox WHERE group_id = :groupId AND recipient_did = :recipientDid")
    suspend fun remove(groupId: String, recipientDid: String): Int

    /**
     * Drop [groupId]'s whole queue.
     *
     * @return the number of rows removed
     */
    @Query("DELETE FROM group_roster_outbox WHERE group_id = :groupId")
    suspend fun clearGroup(groupId: String): Int

    /** Queues for [to] what was queued for [from]: a member who moved to a new group DID. */
    @Query("UPDATE OR IGNORE group_roster_outbox SET recipient_did = :to WHERE group_id = :groupId AND recipient_did = :from")
    suspend fun retarget(groupId: String, from: String, to: String): Int
}

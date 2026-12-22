package com.nyx.nyxchat.data.local.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.nyx.nyxchat.data.local.database.entity.GroupPendingFrameEntity

/**
 * Data Access Object for the frames that arrived before the roster naming their sender.
 */
@Dao
interface GroupPendingFrameDao {

    /**
     * IGNORE: a frame already kept stays as it is, in its place in the order.
     *
     * @return the new row id, or -1 when the same frame was already kept
     */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(row: GroupPendingFrameEntity): Long

    /** Drop every frame received before [cutoff], in every group. */
    @Query("DELETE FROM group_pending_frames WHERE received_at < :cutoff")
    suspend fun deleteOlderThan(cutoff: Long): Int

    /** Drop all but the [keep] newest frames [senderDid] has kept for [groupId]. */
    @Query(
        "DELETE FROM group_pending_frames WHERE group_id = :groupId AND sender_did = :senderDid AND id NOT IN " +
            "(SELECT id FROM group_pending_frames WHERE group_id = :groupId AND sender_did = :senderDid " +
            "ORDER BY id DESC LIMIT :keep)",
    )
    suspend fun trimSender(groupId: String, senderDid: String, keep: Int): Int

    @Query("SELECT COUNT(*) FROM group_pending_frames WHERE group_id = :groupId")
    suspend fun count(groupId: String): Int

    /** The bytes of the frames kept for [groupId], as UTF-8 (the column is text, and LENGTH of text counts characters). */
    @Query("SELECT COALESCE(SUM(LENGTH(CAST(frame AS BLOB))), 0) FROM group_pending_frames WHERE group_id = :groupId")
    suspend fun totalBytes(groupId: String): Long

    /** The sender with the most frames kept for [groupId]; of equals, the one whose newest frame is newest. */
    @Query(
        "SELECT sender_did FROM group_pending_frames WHERE group_id = :groupId " +
            "GROUP BY sender_did ORDER BY COUNT(*) DESC, MAX(id) DESC LIMIT 1",
    )
    suspend fun heaviestSender(groupId: String): String?

    /** Drop the oldest frame [senderDid] has kept for [groupId]. */
    @Query(
        "DELETE FROM group_pending_frames WHERE id = " +
            "(SELECT MIN(id) FROM group_pending_frames WHERE group_id = :groupId AND sender_did = :senderDid)",
    )
    suspend fun deleteOldestOf(groupId: String, senderDid: String): Int

    /** The frames of [groupId] whose sender is a current member of it now, oldest first. */
    @Query(
        "SELECT * FROM group_pending_frames WHERE group_id = :groupId AND sender_did IN " +
            "(SELECT group_did FROM group_members WHERE group_id = :groupId AND is_self = 0 AND left_at IS NULL) " +
            "ORDER BY id ASC",
    )
    suspend fun getReleasable(groupId: String): List<GroupPendingFrameEntity>

    @Query("DELETE FROM group_pending_frames WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("DELETE FROM group_pending_frames WHERE group_id = :groupId")
    suspend fun clearGroup(groupId: String): Int
}

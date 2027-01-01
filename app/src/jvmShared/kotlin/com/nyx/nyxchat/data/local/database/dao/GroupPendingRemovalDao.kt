package com.nyx.nyxchat.data.local.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.nyx.nyxchat.data.local.database.entity.GroupPendingRemovalEntity

/**
 * Data Access Object for the removals from somebody we do not know to be the group's admin
 * (`docs/protocols/groups.md`, "Leaving and removal").
 *
 * Rows are written by a `group-remove` that cannot be applied yet. A row goes when its sender is the admin and it is applied,
 * when its sender is no longer a member, when it is too old, or when the group is no longer ours.
 */
@Dao
interface GroupPendingRemovalDao {

    /**
     * Keep one removal for later.
     *
     * IGNORE: a removal already kept stays as it is, in its place in the order.
     *
     * @return the new row id, or -1 when the same removal from the same sender was already kept
     */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(row: GroupPendingRemovalEntity): Long

    /**
     * Drop all but the [keep] newest rows [senderDid] has kept for [groupId]. Rows of every other
     * sender stay.
     *
     * @return the number of rows dropped
     */
    @Query(
        "DELETE FROM group_pending_removals WHERE group_id = :groupId AND sender_did = :senderDid AND id NOT IN " +
            "(SELECT id FROM group_pending_removals WHERE group_id = :groupId AND sender_did = :senderDid " +
            "ORDER BY id DESC LIMIT :keep)",
    )
    suspend fun trimSender(groupId: String, senderDid: String, keep: Int): Int

    /**
     * Drop all but the [keep] newest rows of [groupId] whose sender is not a current member of it:
     * a DID the group has no row for, a member who left, or one of our own rows. Rows of a sender
     * who is a current member stay, whatever their age.
     *
     * @return the number of rows dropped
     */
    @Query(
        "DELETE FROM group_pending_removals WHERE group_id = :groupId " +
            "AND sender_did NOT IN (SELECT group_did FROM group_members " +
            "WHERE group_id = :groupId AND is_self = 0 AND left_at IS NULL) " +
            "AND id NOT IN (SELECT id FROM group_pending_removals WHERE group_id = :groupId " +
            "AND sender_did NOT IN (SELECT group_did FROM group_members " +
            "WHERE group_id = :groupId AND is_self = 0 AND left_at IS NULL) " +
            "ORDER BY id DESC LIMIT :keep)",
    )
    suspend fun trimNonMemberSenders(groupId: String, keep: Int): Int

    /**
     * Every removal kept for [groupId], oldest first.
     */
    @Query("SELECT * FROM group_pending_removals WHERE group_id = :groupId ORDER BY id ASC")
    suspend fun getForGroup(groupId: String): List<GroupPendingRemovalEntity>

    /** Drops the removal [id], once it was applied or can never be. */
    @Query("DELETE FROM group_pending_removals WHERE id = :id")
    suspend fun delete(id: Long)

    /** Drops the removals of every group received before [cutoff]. */
    @Query("DELETE FROM group_pending_removals WHERE received_at < :cutoff")
    suspend fun deleteReceivedBefore(cutoff: Long): Int

    /**
     * Drop every removal kept for [groupId].
     *
     * @return the number of rows dropped
     */
    @Query("DELETE FROM group_pending_removals WHERE group_id = :groupId")
    suspend fun clearGroup(groupId: String): Int
}

package com.nyx.nyxchat.data.local.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.nyx.nyxchat.data.local.database.entity.EndedGroupMembershipEntity
import kotlinx.coroutines.flow.Flow

/**
 * Data Access Object for our ended group memberships (`docs/protocols/groups.md`, "Leaving and removal"): the group
 * DIDs we no longer hold a member row for, why each membership ended, and whether the DID's keys
 * have been deleted from Navia.
 */
@Dao
interface EndedGroupMembershipDao {

    /**
     * Record that the membership of [row]'s group DID ended.
     *
     * IGNORE: a DID ends one membership, and the first record of it stays.
     *
     * @return the new row id, or -1 when the DID was already recorded
     */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun record(row: EndedGroupMembershipEntity): Long

    /**
     * The memberships that ended before [endedBefore] whose DID still has its keys in Navia,
     * oldest first.
     */
    @Query(
        "SELECT * FROM ended_group_memberships WHERE keys_deleted_at IS NULL AND ended_at < :endedBefore " +
            "ORDER BY ended_at ASC",
    )
    suspend fun getWithKeysEndedBefore(endedBefore: Long): List<EndedGroupMembershipEntity>

    /** The group DIDs of ended memberships whose keys are still in Navia: the mediator may still have them bound to this account. */
    @Query("SELECT our_group_did FROM ended_group_memberships WHERE keys_deleted_at IS NULL")
    suspend fun getDidsWithKeys(): List<String>

    /**
     * Record that the keys of [ourGroupDid] are deleted. Touches a row whose keys are still
     * recorded as present only, so the first time stays.
     *
     * @return the number of rows changed (0 or 1)
     */
    @Query(
        "UPDATE ended_group_memberships SET keys_deleted_at = :deletedAt " +
            "WHERE our_group_did = :ourGroupDid AND keys_deleted_at IS NULL",
    )
    suspend fun markKeysDeleted(ourGroupDid: String, deletedAt: Long): Int

    /**
     * Whether the keys of [ourGroupDid] have been deleted, so nothing can be packed from it.
     */
    @Query("SELECT COUNT(*) > 0 FROM ended_group_memberships WHERE our_group_did = :ourGroupDid AND keys_deleted_at IS NOT NULL")
    suspend fun areKeysDeleted(ourGroupDid: String): Boolean

    /**
     * Delete the rows whose keys are gone and whose group conversation was deleted: nothing reads
     * them any more, and a deleted group keeps none of its DIDs at rest.
     *
     * @return the number of rows deleted
     */
    @Query(
        "DELETE FROM ended_group_memberships WHERE keys_deleted_at IS NOT NULL " +
            "AND group_id NOT IN (SELECT id FROM conversations)",
    )
    suspend fun deleteSettledOfDeletedGroups(): Int

    /**
     * The groups the chat says we were removed from: the most recent ended membership is one the
     * group's creator ended by removing us, or one in a group that never took us in
     * (`NOT_TAKEN_IN`). A group we joined again keeps its row; whether the group is still closed
     * is the conversation's to say.
     */
    @Query(
        "SELECT ended.group_id FROM ended_group_memberships AS ended WHERE ended.reason IN ('REMOVED', 'NOT_TAKEN_IN') " +
            "AND NOT EXISTS (SELECT 1 FROM ended_group_memberships AS later " +
            "WHERE later.group_id = ended.group_id AND later.ended_at > ended.ended_at)",
    )
    fun getGroupsWeWereRemovedFrom(): Flow<List<String>>

    /**
     * Whether the group's creator removed us from [groupId] and nothing but a `NOT_TAKEN_IN` ended
     * there since, so that only the creator may invite us back. A refusal is no removal, and it
     * hides none.
     */
    @Query(
        "SELECT COUNT(*) > 0 FROM ended_group_memberships AS ended WHERE ended.group_id = :groupId " +
            "AND ended.reason = 'REMOVED' AND NOT EXISTS (SELECT 1 FROM ended_group_memberships AS later " +
            "WHERE later.group_id = ended.group_id AND later.ended_at > ended.ended_at AND later.reason <> 'NOT_TAKEN_IN')",
    )
    suspend fun wereWeRemovedFrom(groupId: String): Boolean

    /** When the membership under [ourGroupDid] ended, by a leave or a removal; null while it has not. */
    @Query("SELECT ended_at FROM ended_group_memberships WHERE our_group_did = :ourGroupDid")
    suspend fun endedAt(ourGroupDid: String): Long?
}

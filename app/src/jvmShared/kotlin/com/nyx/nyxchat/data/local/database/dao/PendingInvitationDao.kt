package com.nyx.nyxchat.data.local.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.nyx.nyxchat.data.local.database.entity.PendingInvitationEntity
import kotlinx.coroutines.flow.Flow

/**
 * DAO of the incoming connection INVITEs waiting for the user's answer ([PendingInvitationEntity]).
 */
@Dao
interface PendingInvitationDao {

    /**
     * IGNORE: an INVITE already waiting keeps its row, and its place in the order, when the same
     * INVITE is handled again.
     *
     * @return the new row id, or -1 when the invitation was already stored
     */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(row: PendingInvitationEntity): Long

    /** Every invitation waiting, oldest first, re-emitted on each change. */
    @Query("SELECT * FROM pending_invitations ORDER BY received_at ASC, rowid ASC")
    fun observeAll(): Flow<List<PendingInvitationEntity>>

    @Query("SELECT * FROM pending_invitations WHERE invite_id = :inviteId AND sender_did = :senderDid")
    suspend fun get(inviteId: String, senderDid: String): PendingInvitationEntity?

    /** The invitation was answered. @return how many rows went */
    @Query("DELETE FROM pending_invitations WHERE invite_id = :inviteId AND sender_did = :senderDid")
    suspend fun delete(inviteId: String, senderDid: String): Int

    /** Every invitation that named this nonce: once one scan is accepted, the others are moot. */
    @Query("DELETE FROM pending_invitations WHERE invite_id = :inviteId")
    suspend fun deleteByInviteId(inviteId: String): Int

    /** Drops the invitations stored strictly before [cutoff]. @return how many rows went */
    @Query("DELETE FROM pending_invitations WHERE received_at < :cutoff")
    suspend fun deleteReceivedBefore(cutoff: Long): Int
}

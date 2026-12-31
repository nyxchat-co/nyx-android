package com.nyx.nyxchat.data.local.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.nyx.nyxchat.data.local.database.entity.GroupInviteEntity
import com.nyx.nyxchat.data.local.database.entity.IncomingGroupInviteEntity
import kotlinx.coroutines.flow.Flow

/** A group DID and the pairwise DID of the contact an invite tied it to. */
data class GroupDidLink(val groupDid: String, val pairwiseDid: String) {
    override fun toString() = "GroupDidLink"
}

/**
 * Data Access Object for group invite operations.
 *
 * Handles both outgoing invites (we send) and incoming invites (we receive).
 * Used for tracking invite nonces for validation when accepts are received.
 */
@Dao
interface GroupInviteDao {

    // Outgoing Invites (we sent)

    /**
     * Insert a new outgoing group invite.
     * Used when we invite someone to a group.
     */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertGroupInvite(invite: GroupInviteEntity)

    /**
     * Get all pending outgoing invites for a group.
     */
    @Query("SELECT * FROM group_invites WHERE group_id = :groupId AND status = 'PENDING' ORDER BY created_at DESC")
    suspend fun getPendingInvitesForGroup(groupId: String): List<GroupInviteEntity>

    /** The invites stored for a round that have not had their turn, oldest first. */
    @Query("SELECT * FROM group_invites WHERE status = 'QUEUED' ORDER BY created_at ASC")
    suspend fun getQueuedInvites(): List<GroupInviteEntity>

    @Query("SELECT * FROM group_invites WHERE group_id = :groupId AND invitee_pairwise_did = :inviteeDid AND status = 'QUEUED' LIMIT 1")
    suspend fun getQueuedInvite(groupId: String, inviteeDid: String): GroupInviteEntity?

    /** Takes the queued invite of [nonce] for its send, just before it: 1 when it was still queued. */
    @Query("UPDATE group_invites SET status = 'PENDING' WHERE nonce = :nonce AND status = 'QUEUED'")
    suspend fun claimQueued(nonce: String): Int

    /** Gives back a claim ([claimQueued]) whose invite did not leave. */
    @Query("UPDATE group_invites SET status = 'QUEUED' WHERE nonce = :nonce AND status = 'PENDING'")
    suspend fun requeue(nonce: String)

    /** Ends the queued invite of [inviteeDid], which can never be sent. */
    @Query("UPDATE group_invites SET status = 'EXPIRED' WHERE group_id = :groupId AND invitee_pairwise_did = :inviteeDid AND status = 'QUEUED'")
    suspend fun expireQueued(groupId: String, inviteeDid: String)

    /** Whether an invite for [groupId] that was out by [writtenAt] still waits for its answer. */
    @Query("SELECT EXISTS(SELECT 1 FROM group_invites WHERE group_id = :groupId AND status = 'PENDING' AND created_at <= :writtenAt)")
    suspend fun hasPendingInviteBy(groupId: String, writtenAt: Long): Boolean

    /**
     * Get all outgoing invites for a group (any status).
     */
    @Query("SELECT * FROM group_invites WHERE group_id = :groupId ORDER BY created_at DESC")
    suspend fun getAllInvitesForGroup(groupId: String): List<GroupInviteEntity>

    /**
     * Find outgoing invite by nonce.
     * Used to validate group-invite-accept messages.
     */
    @Query("SELECT * FROM group_invites WHERE nonce = :nonce")
    suspend fun findInviteByNonce(nonce: String): GroupInviteEntity?

    /**
     * Find an outgoing invite by nonce and groupId that an accept can still answer: one that is
     * PENDING, or one our own leave CANCELLED, whose accepter is then owed our `group-leave`.
     * More strict validation for accepts.
     */
    @Query("SELECT * FROM group_invites WHERE nonce = :nonce AND group_id = :groupId AND status IN ('PENDING', 'CANCELLED')")
    suspend fun findAnswerableInvite(nonce: String, groupId: String): GroupInviteEntity?

    /**
     * Update invite status by nonce (used when accepting).
     */
    @Query("UPDATE group_invites SET status = :status WHERE nonce = :nonce")
    suspend fun updateInviteStatusByNonce(nonce: String, status: String)

    /**
     * Records the group DID the accept of the invite with [nonce] came from (`docs/protocols/groups.md`, "Creating and joining").
     * Written once: an invite that already names an accepter keeps it.
     *
     * @return 1 when the link was written, 0 when the invite is gone or already names one
     */
    @Query("UPDATE group_invites SET accepter_group_did = :accepterGroupDid WHERE nonce = :nonce AND accepter_group_did IS NULL")
    suspend fun recordAccepterGroupDid(nonce: String, accepterGroupDid: String): Int

    /**
     * Whether linking [pairwiseDid] to [groupDid] in [groupId] would contradict a link this device
     * already holds for that group: [groupDid] answered one of our invites to another contact, an
     * invite of ours to [pairwiseDid] was answered from another group DID, or an invite to us
     * named [groupDid] as the group DID of another contact, or named another group DID for
     * [pairwiseDid]. Invites of every status count.
     *
     * Another group DID of [pairwiseDid]'s whose membership in [groupId] ended here (its member row
     * is a tombstone) contradicts nothing: a contact who left or was removed and is invited again
     * joins under a new group DID (`docs/protocols/groups.md`). A group DID stays one
     * contact's for good, so [groupDid] answering for another contact always counts.
     */
    @Query(
        "SELECT EXISTS(SELECT 1 FROM group_invites WHERE group_id = :groupId AND accepter_group_did IS NOT NULL " +
            "AND ((accepter_group_did = :groupDid AND invitee_pairwise_did != :pairwiseDid) " +
            "OR (invitee_pairwise_did = :pairwiseDid AND accepter_group_did != :groupDid " +
            "AND NOT EXISTS(SELECT 1 FROM group_members AS ended WHERE ended.group_id = :groupId " +
            "AND ended.group_did = group_invites.accepter_group_did AND ended.left_at IS NOT NULL)))) " +
            "OR EXISTS(SELECT 1 FROM incoming_group_invites WHERE group_id = :groupId " +
            "AND ((inviter_group_did = :groupDid AND inviter_pairwise_did != :pairwiseDid) " +
            "OR (inviter_pairwise_did = :pairwiseDid AND inviter_group_did != :groupDid " +
            "AND NOT EXISTS(SELECT 1 FROM group_members AS ended WHERE ended.group_id = :groupId " +
            "AND ended.group_did = incoming_group_invites.inviter_group_did AND ended.left_at IS NOT NULL))))",
    )
    suspend fun isLinkContradicted(groupId: String, pairwiseDid: String, groupDid: String): Boolean

    /**
     * Follows a contact whose chat moved to [to]: the accepted invites that tie a group member to the contact by [from] tie them
     * by [to] instead, so the member keeps the chat, the picture and the colour of the contact. One that waits for its turn
     * goes to [to].
     */
    @Query("UPDATE group_invites SET invitee_pairwise_did = :to WHERE invitee_pairwise_did = :from AND (accepter_group_did IS NOT NULL OR status = 'QUEUED')")
    suspend fun repointInviteePairwise(from: String, to: String): Int

    /** The same for the invites we accepted, which name the inviter by their pairwise DID. */
    @Query("UPDATE incoming_group_invites SET inviter_pairwise_did = :to WHERE inviter_pairwise_did = :from AND status = 'ACCEPTED'")
    suspend fun repointInviterPairwise(from: String, to: String): Int

    /**
     * Mark every PENDING or QUEUED invite of a group CANCELLED: we left the group they invite into.
     */
    @Query("UPDATE group_invites SET status = 'CANCELLED' WHERE group_id = :groupId AND status IN ('PENDING', 'QUEUED')")
    suspend fun cancelPendingInvitesForGroup(groupId: String)

    /**
     * Delete all invites for a group.
     */
    @Query("DELETE FROM group_invites WHERE group_id = :groupId")
    suspend fun deleteInvitesForGroup(groupId: String)

    // Incoming Invites (we received)

    /**
     * Insert an incoming group invite.
     * Used when we receive an invite from someone.
     */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertIncomingInvite(invite: IncomingGroupInviteEntity)

    /**
     * Get all pending incoming invites.
     * Returns Flow for UI observation.
     */
    @Query("SELECT * FROM incoming_group_invites WHERE status IN ('PENDING', 'REVIVED') ORDER BY received_at DESC")
    fun getPendingIncomingInvites(): Flow<List<IncomingGroupInviteEntity>>

    /**
     * Get all pending incoming invites (snapshot).
     */
    @Query("SELECT * FROM incoming_group_invites WHERE status IN ('PENDING', 'REVIVED') ORDER BY received_at DESC")
    suspend fun getPendingIncomingInvitesSnapshot(): List<IncomingGroupInviteEntity>

    /** The invite into [groupId] from the member [inviterGroupDid]: one that still waits first, then the newest. */
    @Query(
        "SELECT * FROM incoming_group_invites WHERE group_id = :groupId AND inviter_group_did = :inviterGroupDid " +
            "ORDER BY status IN ('PENDING', 'REVIVED') DESC, received_at DESC LIMIT 1",
    )
    suspend fun findIncomingInviteFrom(groupId: String, inviterGroupDid: String): IncomingGroupInviteEntity?

    /**
     * Find incoming invite by ID.
     */
    @Query("SELECT * FROM incoming_group_invites WHERE id = :inviteId")
    suspend fun getIncomingInviteById(inviteId: String): IncomingGroupInviteEntity?

    /**
     * Find incoming invite by nonce and groupId.
     * Used to check if we've already received this invite.
     */
    @Query("SELECT * FROM incoming_group_invites WHERE nonce = :nonce AND group_id = :groupId")
    suspend fun findIncomingInvite(nonce: String, groupId: String): IncomingGroupInviteEntity?

    /**
     * The invites to a group that we accepted: the one we joined through, and every later invite to
     * the same group, which is stored as accepted on arrival. Each names its inviter's pairwise DID
     * and the group DID they invited us from.
     */
    @Query("SELECT * FROM incoming_group_invites WHERE group_id = :groupId AND status = 'ACCEPTED'")
    suspend fun getAcceptedIncomingInvites(groupId: String): List<IncomingGroupInviteEntity>

    /**
     * Update incoming invite status by ID.
     */
    @Query("UPDATE incoming_group_invites SET status = :status WHERE id = :inviteId")
    suspend fun updateIncomingInviteStatus(inviteId: String, status: String)

    /**
     * Delete all incoming invites for a group.
     */
    @Query("DELETE FROM incoming_group_invites WHERE group_id = :groupId")
    suspend fun deleteIncomingInvitesForGroup(groupId: String)
}

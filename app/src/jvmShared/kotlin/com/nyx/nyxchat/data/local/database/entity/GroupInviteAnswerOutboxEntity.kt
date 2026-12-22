package com.nyx.nyxchat.data.local.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity

/**
 * One invite to a group we are already in whose inviter still has to receive our answer
 * (`docs/protocols/groups.md`, "Creating and joining"): the `group-invite-accept` from the group DID we hold there, which settles
 * their invite.
 *
 * Written in the transaction that stores the invite as accepted, and removed once its frame has
 * been handed to the socket, or once the answer is no longer owed: the group is no longer ACTIVE for
 * us, we are in it under another group DID, or the inviter is no longer a current member. The frame
 * carries the name our own member row holds when it goes out.
 *
 * [ourPairwiseDid] is the answer's `invitee`, our DID in the chat the invite came over. The stored
 * invite does not keep the `invitee` it arrived with, so this row is the only place it is recorded.
 *
 * Composite primary key (groupId, nonce): an invite is answered once, however often its frame
 * arrives. The key's `group_id` prefix serves every per-group query, so the table needs no extra
 * index.
 */
@Entity(
    tableName = "group_invite_answer_outbox",
    primaryKeys = ["group_id", "nonce"],
)
data class GroupInviteAnswerOutboxEntity(
    @ColumnInfo(name = "group_id")
    val groupId: String,

    // The nonce of the invite answered, which the answer carries back
    @ColumnInfo(name = "nonce")
    val nonce: String,

    // The inviter's group DID, which the answer is sent to
    @ColumnInfo(name = "inviter_group_did")
    val inviterGroupDid: String,

    // Our group DID in the group when the invite arrived, which the answer is sent from
    @ColumnInfo(name = "our_group_did")
    val ourGroupDid: String,

    // Our DID in the chat the invite came over, the answer's `invitee`
    @ColumnInfo(name = "our_pairwise_did")
    val ourPairwiseDid: String,

    @ColumnInfo(name = "queued_at")
    val queuedAt: Long,
) {
    // The time only: every other field is a group id, a nonce or a DID
    override fun toString(): String = "GroupInviteAnswerOutboxEntity(queuedAt=$queuedAt)"
}

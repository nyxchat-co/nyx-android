package com.nyx.nyxchat.data.local.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Entity representing a pending group invite in the database.
 * Tracks invites we've sent so we can validate accepts.
 *
 * [toString] names the status only: the row carries DIDs and the invite's nonce.
 */
@Entity(
    tableName = "group_invites",
    indices = [
        Index(value = ["group_id"]),
        Index(value = ["nonce"], unique = true),
    ],
)
data class GroupInviteEntity(
    @PrimaryKey
    val id: String,

    @ColumnInfo(name = "group_id")
    val groupId: String,

    @ColumnInfo(name = "invitee_pairwise_did")
    val inviteePairwiseDid: String,

    @ColumnInfo(name = "inviter_group_did")
    val inviterGroupDid: String,

    @ColumnInfo(name = "nonce")
    val nonce: String,

    @ColumnInfo(name = "contact_name")
    val contactName: String,

    @ColumnInfo(name = "created_at")
    val createdAt: Long,

    // PENDING, QUEUED (stored for a round, not sent yet), ACCEPTED, REJECTED, EXPIRED, CANCELLED
    @ColumnInfo(name = "status")
    val status: String,

    /**
     * The group DID the accept of this invite came from: the link between the pairwise DID we
     * invited and their group DID (`docs/protocols/groups.md`, "Creating and joining"). Null while the invite is unanswered, when
     * that group DID is already linked to another contact in the group, and for every invite
     * accepted before schema v12.
     */
    @ColumnInfo(name = "accepter_group_did")
    val accepterGroupDid: String? = null,
) {
    override fun toString(): String = "GroupInviteEntity(status=$status)"
}

/**
 * Entity representing an incoming group invite we've received.
 */
@Entity(
    tableName = "incoming_group_invites",
    indices = [
        Index(value = ["group_id"]),
        Index(value = ["nonce"]),
    ],
)
data class IncomingGroupInviteEntity(
    @PrimaryKey
    val id: String,

    @ColumnInfo(name = "group_id")
    val groupId: String,

    @ColumnInfo(name = "inviter_group_did")
    val inviterGroupDid: String,

    @ColumnInfo(name = "inviter_pairwise_did")
    val inviterPairwiseDid: String,

    @ColumnInfo(name = "inviter_name")
    val inviterName: String,

    /**
     * Group name carried in the invite body. Nullable: added in schema v4, and a peer that omits
     * `group_name` leaves it null.
     */
    @ColumnInfo(name = "group_name")
    val groupName: String? = null,

    @ColumnInfo(name = "nonce")
    val nonce: String,

    @ColumnInfo(name = "received_at")
    val receivedAt: Long,

    // PENDING, ACCEPTED, REJECTED; REVIVED once an ignored invite was sent again, IGNORED when that is ignored too
    @ColumnInfo(name = "status")
    val status: String,

    /**
     * The group DID of the group's creator, the invite's `admin_did` (`docs/protocols/groups.md`, "Leaving and removal").
     * Nullable: added in schema v13, and an inviter that does not know it, or an older client,
     * leaves it out.
     */
    @ColumnInfo(name = "admin_did")
    val adminDid: String? = null,

    /**
     * The inviter's `rk` as JSON text (`ik`, `otk`, `kem`, `caps`): what the Olm session to the inviter's group
     * DID starts from when the invite is accepted. Null for a row stored without one.
     */
    @ColumnInfo(name = "rk")
    val rk: String? = null,

    /** The `timer` of the invite body: the group's disappearing-messages setting when we were invited. Null when it carried none. */
    @ColumnInfo(name = "timer_secs")
    val timerSecs: Int? = null,

    @ColumnInfo(name = "timer_rev")
    val timerRev: Long? = null,
) {
    // The status only: the row carries DIDs, names and the invite's nonce
    override fun toString(): String = "IncomingGroupInviteEntity(status=$status)"
}

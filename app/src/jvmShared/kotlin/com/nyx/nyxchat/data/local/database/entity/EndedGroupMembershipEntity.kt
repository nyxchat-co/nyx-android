package com.nyx.nyxchat.data.local.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * A membership of ours in a group that has ended: we left the group, or its creator removed us
 * (`docs/protocols/groups.md`, "Leaving and removal").
 *
 * Ending a membership deletes our member row, so this row is where the group DID we held there,
 * [ourGroupDid], is still recorded. It serves two things:
 * - the keys of that DID are deleted from Navia once nothing is owed from it any more, and
 *   [keysDeletedAt] records that they were;
 * - the chat and the chat list say whether we left the group or were removed from it, by the
 *   [reason] of the group's most recent row.
 *
 * Written in the transaction that ends the membership. A group DID is made for one membership and
 * never used again, so it is the primary key; joining the group again later makes a new DID, and
 * ending that membership writes a second row.
 */
@Entity(
    tableName = "ended_group_memberships",
    indices = [Index(value = ["group_id"])],
)
data class EndedGroupMembershipEntity(
    @PrimaryKey
    @ColumnInfo(name = "our_group_did")
    val ourGroupDid: String,

    @ColumnInfo(name = "group_id")
    val groupId: String,

    // A GroupMemberLeftReason name: LEFT for our own leave, REMOVED when the creator removed us, NOT_TAKEN_IN when the group never took us in
    @ColumnInfo(name = "reason")
    val reason: String,

    // When the membership ended, in epoch millis
    @ColumnInfo(name = "ended_at")
    val endedAt: Long,

    // When the DID's keys were deleted from Navia; null while they are still there
    @ColumnInfo(name = "keys_deleted_at")
    val keysDeletedAt: Long? = null,
) {
    // The reason only: the row carries our group DID and the group id
    override fun toString(): String = "EndedGroupMembershipEntity(reason=$reason)"
}

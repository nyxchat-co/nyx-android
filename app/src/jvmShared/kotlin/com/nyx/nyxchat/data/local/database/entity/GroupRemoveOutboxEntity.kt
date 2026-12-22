package com.nyx.nyxchat.data.local.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity

/**
 * One member of a group who still has to receive a `group-remove` we sent as the group's creator
 * (`docs/protocols/groups.md`, "Leaving and removal").
 *
 * The removal writes one row per member who was current when it was made, the removed member
 * included, and a roster that adds a member later writes one for that member; a row goes once its
 * frame has been handed to the socket. [ourGroupDid] is the
 * group DID the frame is sent from, the creator's, kept on the row as the leave outbox keeps it,
 * so a removal still owed when we leave the group can go out after our member row is gone.
 *
 * Composite primary key (groupId, removedDid, recipientDid): a recipient is owed one frame per
 * member removed. A leave lives in its own table, `group_leave_outbox`, so a removal and a leave
 * owed to the same recipient never share a row. The key's `group_id` prefix serves every
 * per-group query, so the table needs no extra index.
 */
@Entity(
    tableName = "group_remove_outbox",
    primaryKeys = ["group_id", "removed_did", "recipient_did"],
)
data class GroupRemoveOutboxEntity(
    @ColumnInfo(name = "group_id")
    val groupId: String,

    // The group DID of the member who was removed, the frame's `body.did`
    @ColumnInfo(name = "removed_did")
    val removedDid: String,

    // The recipient's group DID
    @ColumnInfo(name = "recipient_did")
    val recipientDid: String,

    // The group DID we removed the member from, which the frame is sent from
    @ColumnInfo(name = "our_group_did")
    val ourGroupDid: String,

    @ColumnInfo(name = "queued_at")
    val queuedAt: Long,
) {
    // The time only: every other field is a group id or a DID
    override fun toString(): String = "GroupRemoveOutboxEntity(queuedAt=$queuedAt)"
}

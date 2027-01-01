package com.nyx.nyxchat.data.local.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity

/**
 * One member of a group we left who still has to receive our `group-leave` (`docs/protocols/groups.md`,
 * E4.1a, "Carolina strana").
 *
 * Leaving deletes every current member row of the group, ours included, so the row keeps the group
 * DID we left from in [ourGroupDid]: it is the only place that DID is still recorded, and the frame
 * has to come from it. A row is written by the leave, or later by an accept of an invite the leave
 * cancelled, and removed once its frame has been handed to the socket.
 *
 * A row from a DID we are still in the group under is one accepter we refused, who is owed a
 * `group-refused` in place of a leave.
 *
 * Composite primary key (groupId, ourGroupDid, recipientDid): a recipient is owed one leave per
 * group DID of ours. A group we rejoin later gets a new group DID, so leaving it again owes the
 * same recipient a second, separate frame. The key's `group_id` prefix serves every per-group
 * query, so the table needs no extra index.
 */
@Entity(
    tableName = "group_leave_outbox",
    primaryKeys = ["group_id", "our_group_did", "recipient_did"],
)
data class GroupLeaveOutboxEntity(
    @ColumnInfo(name = "group_id")
    val groupId: String,

    // The recipient's group DID, the value `group_members.group_did` held before the leave
    @ColumnInfo(name = "recipient_did")
    val recipientDid: String,

    // The group DID we left from, which the frame is sent from
    @ColumnInfo(name = "our_group_did")
    val ourGroupDid: String,

    @ColumnInfo(name = "queued_at")
    val queuedAt: Long,

    // Whether the leave also asks the recipient to delete every message we sent to the group; every retry carries it
    @ColumnInfo(name = "erase")
    val erase: Boolean = false,

    // The earliest the frame may leave: the half of a leave from a moving group's second DID waits minutes after the first
    @ColumnInfo(name = "not_before", defaultValue = "0")
    val notBefore: Long = 0,

    // The member the leaving admin names to take over, in every row of the leave; null for a leave that hands nothing over
    @ColumnInfo(name = "successor_did")
    val successorDid: String? = null,
)

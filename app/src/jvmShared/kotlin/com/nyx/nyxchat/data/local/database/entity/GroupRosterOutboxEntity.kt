package com.nyx.nyxchat.data.local.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity

/**
 * One group member still waiting for the group's `group-members` roster.
 *
 * The row records the obligation, not the frame: a replay always builds the roster from the
 * current member table under a fresh message id, so a recipient who waited through several
 * accepts gets one roster naming everybody.
 *
 * Composite primary key (groupId, recipientDid): a recipient is either queued for a group or not,
 * and re-queuing only refreshes [queuedAt]. The key's `group_id` prefix serves every per-group
 * query, so the table needs no extra index.
 */
@Entity(
    tableName = "group_roster_outbox",
    primaryKeys = ["group_id", "recipient_did"],
)
data class GroupRosterOutboxEntity(
    @ColumnInfo(name = "group_id")
    val groupId: String,

    // The recipient's group DID, the same value as `group_members.group_did`
    @ColumnInfo(name = "recipient_did")
    val recipientDid: String,

    @ColumnInfo(name = "queued_at")
    val queuedAt: Long,
)

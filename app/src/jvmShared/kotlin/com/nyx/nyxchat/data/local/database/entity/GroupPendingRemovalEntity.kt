package com.nyx.nyxchat.data.local.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * A `group-remove` from somebody we do not know to be the group's admin (`docs/protocols/groups.md`, "Leaving and removal").
 *
 * Only the admin may remove a member. A removal waits here instead of being dropped, because its sender's outbox lets go of it
 * once the frame reaches the socket and never sends it again: our own member row may not name the admin yet, or the sender may
 * be the next one, with the leave that names them still on its way. The rows whose [senderDid] turns out to be the admin are
 * applied, within `AppConstants.Group.PENDING_REMOVAL_MAX_AGE_MS`. Nothing here is applied before that.
 *
 * At most `AppConstants.Group.MAX_PENDING_REMOVALS_PER_MEMBER` rows per group from each sender who
 * is a current member of it, and `AppConstants.Group.MAX_PENDING_REMOVALS_FROM_NON_MEMBERS` in all
 * from the other senders; a new one pushes out the oldest of its own sender, or of the other
 * senders, so a flood from DIDs anybody can mint never pushes out a member's. [id] orders them,
 * oldest first. The unique index on (groupId, senderDid, removedDid)
 * keeps one row per removal however often its frame arrives, and its `group_id` prefix serves every
 * per-group query.
 */
@Entity(
    tableName = "group_pending_removals",
    indices = [Index(value = ["group_id", "sender_did", "removed_did"], unique = true)],
)
data class GroupPendingRemovalEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0,

    @ColumnInfo(name = "group_id")
    val groupId: String,

    // The authenticated `from` of the frame: applied only if it turns out to be the admin
    @ColumnInfo(name = "sender_did")
    val senderDid: String,

    // The group DID the frame removes, its `body.did`
    @ColumnInfo(name = "removed_did")
    val removedDid: String,

    @ColumnInfo(name = "received_at")
    val receivedAt: Long,
) {
    // The time only: every other field is a group id or a DID
    override fun toString(): String = "GroupPendingRemovalEntity(receivedAt=$receivedAt)"
}

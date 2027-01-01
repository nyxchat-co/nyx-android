package com.nyx.nyxchat.data.local.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index

/**
 * Entity representing a group member in the database.
 *
 * Tracks each member's group-specific DID (different from pairwise DID).
 * Members are identified by their group DID within each group.
 *
 * Composite primary key: (groupId, groupDid) since each member
 * has one unique group DID per group.
 *
 * A member who leaves, or is removed, keeps their row, with [leftAt] set, as a tombstone
 * (`docs/protocols/groups.md`, "Leaving and removal"): routing and sending skip it, the DID-occupancy checks still
 * count it, and its name still signs the member's old messages.
 *
 * Our own row also carries the group DID of the member who created the group, [adminDid]: the
 * only DID a `group-remove` is accepted from (E4.1b).
 */
@Entity(
    tableName = "group_members",
    primaryKeys = ["group_id", "group_did"],
    indices = [
        Index(value = ["group_id"]),
        Index(value = ["group_did"]),
    ],
)
data class GroupMemberEntity(
    @ColumnInfo(name = "group_id")
    val groupId: String,

    @ColumnInfo(name = "group_did")
    val groupDid: String,

    @ColumnInfo(name = "display_name")
    val displayName: String,

    @ColumnInfo(name = "is_self")
    val isSelf: Boolean = false,

    @ColumnInfo(name = "added_at")
    val addedAt: Long,

    // The group DID of who added this member (null on our own row when we created the group)
    @ColumnInfo(name = "added_by_did")
    val addedByDid: String? = null,

    // When the member left the group, in epoch millis; null while they are a member
    @ColumnInfo(name = "left_at")
    val leftAt: Long? = null,

    // Why they left, a GroupMemberLeftReason name; null while they are a member
    @ColumnInfo(name = "left_reason")
    val leftReason: String? = null,

    // On our own row, the group DID of the group's admin as this device knows it, null while we do not know it: the only one
    // that decides anything. On another member's row, the admin as that member last said: on the tombstone of a member who left,
    // who their leave named; null where they said nothing
    @ColumnInfo(name = "admin_did")
    val adminDid: String? = null,

    /** The revision of [displayName] as the member set it; 0 until a `profile` frame of theirs is taken. */
    @ColumnInfo(name = "name_rev", defaultValue = "0")
    val nameRev: Long = 0,

    /** On the tombstone of a DID the member moved away from (`MOVED`): the DID they moved to, so a removal naming the old one finds them. */
    @ColumnInfo(name = "moved_to")
    val movedTo: String? = null,
) {
    override fun toString(): String = "GroupMemberEntity(isSelf=$isSelf, left=${leftAt != null})"
}

package com.nyx.nyxchat.data.local.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey

/**
 * The ring key of a DID in the group [groupId], our own or the one a member's DID handed us (`docs/protocols/group-calls.md`,
 * "Ring wake"): a ring to that DID carries a token derived from it. [n] orders the keys of one DID; [sentN] is the `n` of our own
 * key queued to it, or 0 when it is owed ours again. A linked device keeps there, negated, when it owes it next. Never part of a
 * backup.
 */
@Entity(
    tableName = "group_ring_keys",
    primaryKeys = ["group_id", "did"],
    foreignKeys = [
        ForeignKey(
            entity = ConversationEntity::class,
            parentColumns = ["id"],
            childColumns = ["group_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class GroupRingKeyEntity(
    @ColumnInfo(name = "group_id")
    val groupId: String,

    @ColumnInfo(name = "did")
    val did: String,

    @ColumnInfo(name = "key", typeAffinity = ColumnInfo.BLOB)
    val key: ByteArray?,

    @ColumnInfo(name = "n")
    val n: Long?,

    @ColumnInfo(name = "sent_n")
    val sentN: Long?,
) {
    // The key rings the DID it belongs to
    override fun toString(): String = "GroupRingKeyEntity(n=$n)"

    override fun equals(other: Any?): Boolean = other is GroupRingKeyEntity &&
        groupId == other.groupId &&
        did == other.did &&
        (key contentEquals other.key) &&
        n == other.n &&
        sentN == other.sentN

    override fun hashCode(): Int = 31 * groupId.hashCode() + did.hashCode()
}

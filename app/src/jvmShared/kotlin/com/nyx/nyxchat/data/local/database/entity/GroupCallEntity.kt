package com.nyx.nyxchat.data.local.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * A group call this device knows of (`docs/protocols/group-calls.md`): one row per `gcall-start`, ours or a member's. [secret]
 * is the call's 32 bytes of secret and is set to null when the call ends or after 12 hours; it is never
 * part of a backup.
 */
@Entity(
    tableName = "group_calls",
    foreignKeys = [
        ForeignKey(
            entity = ConversationEntity::class,
            parentColumns = ["id"],
            childColumns = ["group_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["group_id"])],
)
data class GroupCallEntity(
    @PrimaryKey
    @ColumnInfo(name = "call_id")
    val callId: String,

    @ColumnInfo(name = "group_id")
    val groupId: String,

    /** The group DID the starter spoke as. */
    @ColumnInfo(name = "starter_did")
    val starterDid: String,

    /** AUDIO or VIDEO. */
    @ColumnInfo(name = "media")
    val media: String,

    /** LIVE or ENDED. */
    @ColumnInfo(name = "status")
    val status: String,

    @ColumnInfo(name = "secret", typeAffinity = ColumnInfo.BLOB)
    val secret: ByteArray?,

    @ColumnInfo(name = "started_at")
    val startedAt: Long,

    @ColumnInfo(name = "received_at")
    val receivedAt: Long,

    @ColumnInfo(name = "ended_at")
    val endedAt: Long? = null,

    @ColumnInfo(name = "own_start")
    val ownStart: Boolean,

    /** When this device last joined the call; null when it never did. */
    @ColumnInfo(name = "joined_at")
    val joinedAt: Long? = null,
) {
    // The secret opens the call's room
    override fun toString(): String = "GroupCallEntity(media=$media, status=$status, own=$ownStart)"

    override fun equals(other: Any?): Boolean = other is GroupCallEntity &&
        callId == other.callId &&
        groupId == other.groupId &&
        starterDid == other.starterDid &&
        media == other.media &&
        status == other.status &&
        (secret contentEquals other.secret) &&
        startedAt == other.startedAt &&
        receivedAt == other.receivedAt &&
        endedAt == other.endedAt &&
        ownStart == other.ownStart &&
        joinedAt == other.joinedAt

    override fun hashCode(): Int = callId.hashCode()
}

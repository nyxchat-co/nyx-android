package com.nyx.nyxchat.data.local.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * A chat or attachment frame from a sender the group's roster does not name yet.
 *
 * A member's first message can reach us before the roster that adds them. The frame is kept here
 * instead of dropped, since the inbound journal ACKs it once the handler returns, and is handed to
 * the handlers again, in [id] order, when a roster makes [senderDid] a member. A frame whose sender
 * never becomes one ages out. The group is the one our own group DID in the frame's `to` belongs to.
 *
 * The unique index keeps one row per sender and wire id however often the frame is redelivered, and
 * its `group_id` prefix serves the per-group queries and the foreign key. The rows go with the
 * conversation.
 */
@Entity(
    tableName = "group_pending_frames",
    foreignKeys = [
        ForeignKey(
            entity = ConversationEntity::class,
            parentColumns = ["id"],
            childColumns = ["group_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["group_id", "sender_did", "wire_id"], unique = true)],
)
data class GroupPendingFrameEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0,

    @ColumnInfo(name = "group_id")
    val groupId: String,

    @ColumnInfo(name = "sender_did")
    val senderDid: String,

    @ColumnInfo(name = "wire_id")
    val wireId: String,

    // The frame exactly as the handler received it
    @ColumnInfo(name = "frame")
    val frame: String,

    @ColumnInfo(name = "received_at")
    val receivedAt: Long,
) {
    // The time only: every other field is a group id, a DID or message content
    override fun toString(): String = "GroupPendingFrameEntity(receivedAt=$receivedAt)"
}

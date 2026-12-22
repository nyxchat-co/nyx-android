package com.nyx.nyxchat.data.local.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One row of the visible call log (`docs/protocols/calls.md`, "On the device"). The clocks are the local wall clock, for
 * display and pruning only, and never travel on the wire.
 */
@Entity(
    tableName = "calls",
    foreignKeys = [
        ForeignKey(
            entity = ConversationEntity::class,
            parentColumns = ["id"],
            childColumns = ["conversation_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["conversation_id"])],
)
data class CallEntity(
    @PrimaryKey
    @ColumnInfo(name = "call_id")
    val callId: String,

    @ColumnInfo(name = "conversation_id")
    val conversationId: String,

    /** OUTGOING or INCOMING. */
    @ColumnInfo(name = "direction")
    val direction: String,

    /** AUDIO or VIDEO. */
    @ColumnInfo(name = "media")
    val media: String,

    /** IN_PROGRESS, ANSWERED, MISSED, DECLINED, CANCELLED, FAILED or BUSY. */
    @ColumnInfo(name = "outcome")
    val outcome: String,

    @ColumnInfo(name = "created_at")
    val createdAt: Long,

    @ColumnInfo(name = "connected_at")
    val connectedAt: Long? = null,

    @ColumnInfo(name = "ended_at")
    val endedAt: Long? = null,
) {
    // The call id and the conversation id link a call to a contact
    override fun toString(): String = "CallEntity(direction=$direction, media=$media, outcome=$outcome)"
}

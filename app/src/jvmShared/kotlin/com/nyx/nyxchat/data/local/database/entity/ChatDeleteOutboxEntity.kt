package com.nyx.nyxchat.data.local.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity

/**
 * A `chat-delete` still owed to the peer of a direct chat we deleted for everyone.
 *
 * It names no conversation and has no foreign key: the conversation is gone when the frame is
 * sent, so the row keeps both DIDs the frame needs, ours to send from and the peer's to send to.
 * Primary key (ourDid, peerDid): one request per pair, however often it is queued. The row is
 * removed once the mediator took the frame, or refused it, or [queuedAt] is older than the control
 * outbox's age bound.
 */
@Entity(
    tableName = "chat_delete_outbox",
    primaryKeys = ["our_did", "peer_did"],
)
data class ChatDeleteOutboxEntity(
    @ColumnInfo(name = "our_did")
    val ourDid: String,

    @ColumnInfo(name = "peer_did")
    val peerDid: String,

    @ColumnInfo(name = "queued_at")
    val queuedAt: Long,
) {
    // Two DIDs of a chat that is gone
    override fun toString(): String = "ChatDeleteOutboxEntity(queuedAt=$queuedAt)"
}

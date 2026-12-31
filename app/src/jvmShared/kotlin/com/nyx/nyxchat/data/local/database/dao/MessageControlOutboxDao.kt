package com.nyx.nyxchat.data.local.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.nyx.nyxchat.data.local.database.entity.MessageControlOutboxEntity

/**
 * The shared outbox of the control frames about a message (a delete, an edit, a reaction, the chat
 * timer, a contact confirmation). A row is "recipient R is owed the current state of target T":
 * queuing it again moves `queued_at` on, and the flusher removes a row only if `queued_at` is still
 * what it read ([removeIfUnchanged]), so a change queued while a frame was in flight stays owed.
 */
@Dao
interface MessageControlOutboxDao {

    /** Queues the row, or moves the queued row with the same key on to its new `queued_at` and payload. */
    @Upsert
    suspend fun enqueue(row: MessageControlOutboxEntity)

    /**
     * When the row with this key was queued, or null when there is none. A caller that queues the
     * key again takes the later of now and this plus one, so no two queuings of a key share a
     * `queued_at` and [removeIfUnchanged] can tell them apart.
     */
    @Query(
        "SELECT queued_at FROM message_control_outbox WHERE kind = :kind AND conversation_id = :conversationId " +
            "AND target_sender_did = :targetSenderDid AND target_wire_id = :targetWireId AND recipient_did = :recipientDid",
    )
    suspend fun queuedAt(
        kind: String,
        conversationId: String,
        targetSenderDid: String,
        targetWireId: String,
        recipientDid: String,
    ): Long?

    @Query("SELECT COUNT(*) FROM message_control_outbox WHERE conversation_id = :conversationId")
    suspend fun countFor(conversationId: String): Int

    @Query("SELECT * FROM message_control_outbox ORDER BY queued_at ASC")
    suspend fun getAll(): List<MessageControlOutboxEntity>

    /**
     * Removes the row with this key if it was queued at [queuedAt].
     *
     * @return 1 when it was removed, 0 when it is gone or was queued again since.
     */
    @Query(
        "DELETE FROM message_control_outbox WHERE kind = :kind AND conversation_id = :conversationId " +
            "AND target_sender_did = :targetSenderDid AND target_wire_id = :targetWireId " +
            "AND recipient_did = :recipientDid AND queued_at = :queuedAt",
    )
    suspend fun removeIfUnchanged(
        kind: String,
        conversationId: String,
        targetSenderDid: String,
        targetWireId: String,
        recipientDid: String,
        queuedAt: Long,
    ): Int

    /** Drops every queued row of [kind] owed to [recipientDid], in every conversation. */
    @Query("DELETE FROM message_control_outbox WHERE kind = :kind AND recipient_did = :recipientDid")
    suspend fun removeAll(kind: String, recipientDid: String): Int
}

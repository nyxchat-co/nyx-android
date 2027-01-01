package com.nyx.nyxchat.data.local.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.nyx.nyxchat.data.local.database.entity.MessageControlOutboxEntity
import com.nyx.nyxchat.data.local.database.entity.RemovalTelling
import kotlinx.coroutines.flow.Flow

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

    /** [MessageControlOutboxEntity.removal] of the queued `devices` row for [recipientDid], or null when there is none. */
    @Query("SELECT removal FROM message_control_outbox WHERE kind = 'DEVICES' AND conversation_id = :conversationId AND recipient_did = :recipientDid")
    suspend fun removalOf(conversationId: String, recipientDid: String): Int?

    /**
     * How many contacts, chat by chat, are still owed the news of a removed linked device. A contact is counted by its root
     * alone: what is queued for one of its own linked devices says nothing of whether the contact knows. A blocked contact
     * is not counted, and a hidden chat never shows that it exists. [upTo] is the highest [MessageControlOutboxEntity.removal] counted.
     */
    @Query(
        "SELECT COUNT(*) FROM message_control_outbox o JOIN conversations c ON c.id = o.conversation_id AND c.blocked = 0 AND c.is_hidden = 0 " +
            "WHERE o.kind = 'DEVICES' AND o.removal > 0 AND o.removal <= :upTo " +
            "AND NOT EXISTS (SELECT 1 FROM devices d WHERE d.device_did = o.recipient_did AND d.root_did <> d.device_did)",
    )
    fun observeRemovalOwed(upTo: Int): Flow<Int>

    /** Every row of a removal that waits for the next frame goes at once. */
    @Query("UPDATE message_control_outbox SET removal = ${RemovalTelling.AT_ONCE} WHERE removal = ${RemovalTelling.QUIET}")
    suspend fun tellRemovalsNow()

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

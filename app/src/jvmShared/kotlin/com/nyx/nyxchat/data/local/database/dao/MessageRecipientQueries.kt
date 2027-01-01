package com.nyx.nyxchat.data.local.database.dao

import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.database.entity.MessageRecipientEntity

/**
 * The per-recipient rows of a group message: who was sent a copy, who still owes an answer and what to replay.
 *
 * Part of [MessageDao], which extends it.
 */
interface MessageRecipientQueries {
    /**
     * Writes a recipient row for each of [rows], and leaves a recipient who already has one as it
     * is.
     */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertRecipients(rows: List<MessageRecipientEntity>)

    /** The recipient rows of [messageId]; empty for a message sent before v11 and for a direct or whistle message. */
    @Query("SELECT * FROM message_recipients WHERE message_id = :messageId")
    suspend fun getRecipients(messageId: String): List<MessageRecipientEntity>

    /**
     * Moves the row of [recipientDid] for [messageId] to [to] only while its status is one of
     * [from], a compare-and-set in one UPDATE like [transitionStatus].
     *
     * @return 1 when the row moved, 0 when it was in another status or does not exist
     */
    @Query(
        "UPDATE message_recipients SET status = :to, updated_at = :now, " +
            "sent_at = CASE WHEN :to = 'SENT' OR (:to = 'DELIVERED' AND sent_at IS NULL) THEN :now ELSE sent_at END " +
            "WHERE message_id = :messageId AND recipient_did = :recipientDid AND status IN (:from)",
    )
    suspend fun transitionRecipientStatus(messageId: String, recipientDid: String, from: List<String>, to: String, now: Long): Int

    /**
     * Moves every recipient row of [messageId] still in `SENDING` to `FAILED`: an attempt that
     * ends, or is found abandoned, leaves no copy it did not settle in `SENDING`.
     *
     * @return how many rows moved
     */
    @Query("UPDATE message_recipients SET status = 'FAILED', updated_at = :now WHERE message_id = :messageId AND status = 'SENDING'")
    suspend fun failSendingRecipients(messageId: String, now: Long): Int

    /**
     * [failSendingRecipients] for the rows that have been in `SENDING` since before [before]: an
     * attempt that started since keeps its own.
     *
     * @return how many rows moved
     */
    @Query(
        "UPDATE message_recipients SET status = 'FAILED', updated_at = :now " +
            "WHERE message_id = :messageId AND status = 'SENDING' AND updated_at < :before",
    )
    suspend fun failStaleSendingRecipients(messageId: String, before: Long, now: Long): Int

    /**
     * The messages with a recipient row left in `SENDING` since before [before].
     *
     * A process death in the middle of a fan-out strands those rows, and the message itself may be
     * `SENT` already, so the stale sweep of messages never reaches them.
     */
    @Query("SELECT DISTINCT message_id FROM message_recipients WHERE status = 'SENDING' AND updated_at < :before")
    suspend fun getMessagesWithStaleSendingRecipients(before: Long): List<String>

    /**
     * Messages left in SENDING that are older than [before].
     *
     * A row moves to SENDING before any network work, so a process death in that window strands
     * it there for good: it is not FAILED, so the outbox never sees it, and it shows a spinner in
     * the chat forever. The outbox sweep uses this to settle them.
     */
    @Query("SELECT * FROM messages WHERE status = 'SENDING' AND timestamp < :before ORDER BY timestamp ASC")
    suspend fun getStaleSendingMessages(before: Long): List<MessageEntity>

    /** How many recipient rows of [messageId] wait for an Olm session (`AWAITING_SESSION`). */
    @Query("SELECT COUNT(*) FROM message_recipients WHERE message_id = :messageId AND status = 'AWAITING_SESSION'")
    suspend fun countAwaitingRecipients(messageId: String): Int

    /** The recipients [messageId] waits for a session with. */
    @Query("SELECT recipient_did FROM message_recipients WHERE message_id = :messageId AND status = 'AWAITING_SESSION'")
    suspend fun getAwaitingRecipientDids(messageId: String): List<String>

    /** Has the observers of [conversationId] read its messages that still wait to go again; nothing of a row changes. */
    @Query("UPDATE messages SET status = status WHERE conversation_id = :conversationId AND status = 'SENDING'")
    suspend fun touchSending(conversationId: String)

    /** Every recipient row waiting for a session, whoever the recipient is. */
    @Query("SELECT * FROM message_recipients WHERE status = 'AWAITING_SESSION'")
    suspend fun getAllAwaitingRecipientRows(): List<MessageRecipientEntity>

    /** The recipient rows waiting for a session with [recipientDid], across every message. */
    @Query("SELECT * FROM message_recipients WHERE recipient_did = :recipientDid AND status = 'AWAITING_SESSION'")
    suspend fun getAwaitingRecipientRows(recipientDid: String): List<MessageRecipientEntity>

    /**
     * The recipient rows of [recipientDid] in one of [statuses] whose copy left this device after [after],
     * and those in one of [heldStatuses] whose copy left after [heldAfter] (the copy's `sent_at`, the
     * message's compose time when none is kept: a message composed before a restore point and posted after
     * it is not in the peer's backup), oldest first
     * under one [limit]: what a peer that lost its sessions may have missed. The two halves have
     * their own bounds because a row not yet delivered is owed whatever its age (within [after]),
     * while a delivered one is owed only past what the peer says it holds. A view-once message
     * whose item was consumed has nothing left to send and is not among them.
     */
    @Query(
        "SELECT r.* FROM message_recipients r JOIN messages m ON m.id = r.message_id " +
            "WHERE r.recipient_did = :recipientDid AND m.from_sync = 0 " +
            "AND ((r.status IN (:statuses) AND COALESCE(r.sent_at, m.timestamp) > :after) OR (r.status IN (:heldStatuses) AND COALESCE(r.sent_at, m.timestamp) > :heldAfter)) " +
            "AND NOT (m.view_once = 1 AND NOT EXISTS (SELECT 1 FROM attachments WHERE attachments.message_id = m.id)) " +
            "ORDER BY m.timestamp ASC LIMIT :limit",
    )
    suspend fun getRecipientRowsSince(
        recipientDid: String,
        statuses: List<String>,
        after: Long,
        heldStatuses: List<String>,
        heldAfter: Long,
        limit: Int,
    ): List<MessageRecipientEntity>

    /**
     * The messages of [conversationId] in one of [statuses] that left this device after [after], and those in one of
     * [heldStatuses] that left after [heldAfter] (`sent_at`, the compose time when none is kept), that [peerDid] did not send, oldest first under one
     * [limit]: our own messages of a direct or whistle conversation (the two halves are bounded
     * apart as in [getRecipientRowsSince]). A `SYSTEM` line is the device's own and has no sender,
     * so it is never one of them, and neither is one our other device sent (it resends that), nor a view-once message whose item was consumed: it
     * has nothing left to send.
     */
    @Query(
        "SELECT * FROM messages WHERE conversation_id = :conversationId AND sender_id != :peerDid " +
            "AND type <> 'SYSTEM' AND from_sync = 0 " +
            "AND ((status IN (:statuses) AND COALESCE(sent_at, timestamp) > :after) OR (status IN (:heldStatuses) AND COALESCE(sent_at, timestamp) > :heldAfter)) " +
            "AND NOT (view_once = 1 AND NOT EXISTS (SELECT 1 FROM attachments WHERE attachments.message_id = messages.id)) " +
            "ORDER BY timestamp ASC LIMIT :limit",
    )
    suspend fun getOwnMessagesSince(
        conversationId: String,
        peerDid: String,
        statuses: List<String>,
        after: Long,
        heldStatuses: List<String>,
        heldAfter: Long,
        limit: Int,
    ): List<MessageEntity>

    /**
     * When the newest message of [conversationId] that [peerDid] did not send and that is `DELIVERED`
     * or `READ` left this device (`sent_at`, the compose time when none is kept): the last proof that
     * the peer took one of our messages in its session. Null when there is none.
     */
    @Query(
        "SELECT MAX(COALESCE(sent_at, timestamp)) FROM messages WHERE conversation_id = :conversationId " +
            "AND sender_id != :peerDid AND type <> 'SYSTEM' AND status IN ('DELIVERED', 'READ')",
    )
    suspend fun getLatestAcknowledgedAt(conversationId: String, peerDid: String): Long?

    /** When the newest `DELIVERED` copy that [recipientDid] holds left this device; null when it holds none. */
    @Query(
        "SELECT MAX(COALESCE(r.sent_at, m.timestamp)) FROM message_recipients r JOIN messages m ON m.id = r.message_id " +
            "WHERE r.recipient_did = :recipientDid AND r.status = 'DELIVERED'",
    )
    suspend fun getLatestAcknowledgedAtOfRecipient(recipientDid: String): Long?

    /** Files the copies of [conversationId]'s messages owed to [from] under [to]: a member who moved to a new group DID. */
    @Query(
        "UPDATE OR IGNORE message_recipients SET recipient_did = :to WHERE recipient_did = :from " +
            "AND message_id IN (SELECT id FROM messages WHERE conversation_id = :conversationId)",
    )
    suspend fun retagRecipient(conversationId: String, from: String, to: String): Int
}

package com.nyx.nyxchat.data.local.database.dao

import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.database.entity.MessagePendingOpEntity
import com.nyx.nyxchat.data.local.database.entity.MessageReactionEntity
import com.nyx.nyxchat.data.local.database.entity.MessageTombstoneEntity
import kotlinx.coroutines.flow.Flow

/**
 * What control frames leave on messages: tombstones, reactions, edits and the ops parked until their target arrives.
 *
 * Part of [MessageDao], which extends it.
 */
interface MessageControlQueries {
    /**
     * Whether a message from [senderDid] with the wire id [wireId] was deleted or expired here and
     * its tombstone still gates at [now]: one past its `purge_at` no longer does.
     */
    @Query(
        "SELECT EXISTS (SELECT 1 FROM message_tombstones WHERE sender_did = :senderDid AND message_id = :wireId " +
            "AND (purge_at IS NULL OR purge_at > :now))",
    )
    suspend fun isTombstoned(senderDid: String, wireId: String, now: Long): Boolean

    /** Writes a tombstone; one that exists is left as it is. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertTombstone(row: MessageTombstoneEntity)

    /** Removes the tombstones whose `purge_at` is before [now]; returns how many. */
    @Query("DELETE FROM message_tombstones WHERE purge_at IS NOT NULL AND purge_at < :now")
    suspend fun pruneTombstones(now: Long): Int

    /** The counter of [reactorDid]'s reaction row on [messageId], or null when it has none. */
    @Query("SELECT at FROM message_reactions WHERE message_id = :messageId AND reactor_did = :reactorDid")
    suspend fun reactionAt(messageId: String, reactorDid: String): Long?

    /** Writes the reaction row, replacing the reactor's earlier one; the caller has compared the counters. */
    @Upsert
    suspend fun upsertReaction(row: MessageReactionEntity)

    /**
     * The newest reaction held on a message that is shown in [conversationId], a removal left out:
     * the one the chat list previews when it is newer than the last message.
     */
    @Query(
        "SELECT message_reactions.* FROM message_reactions INNER JOIN messages ON messages.id = message_reactions.message_id " +
            "WHERE messages.conversation_id = :conversationId AND messages.type <> 'SYSTEM' AND message_reactions.emoji IS NOT NULL " +
            "AND (messages.expires_at IS NULL OR messages.expires_at > $SQL_NOW_MS) " +
            "ORDER BY message_reactions.at DESC, message_reactions.reactor_did ASC LIMIT 1",
    )
    suspend fun getLatestReaction(conversationId: String): MessageReactionEntity?

    /**
     * How many reactions of other people sit on messages of ours, in a direct or group chat that is
     * neither muted nor hidden, set after [since]: what a reaction notification still announces.
     */
    @Query(
        "SELECT COUNT(*) FROM message_reactions INNER JOIN messages ON messages.id = message_reactions.message_id " +
            "INNER JOIN conversations ON conversations.id = messages.conversation_id " +
            "WHERE message_reactions.emoji IS NOT NULL AND message_reactions.at > :since " +
            "AND messages.wire_id = messages.id AND message_reactions.reactor_did <> messages.wire_sender_id " +
            "AND $SQL_NOT_MUTED AND conversations.is_hidden = 0 AND conversations.type IN ('DIRECT', 'GROUP')",
    )
    suspend fun countReactionsToOurMessagesSince(since: Long): Int

    /** Removes every reaction on [messageId], which a delete does: the message is not there to react to. */
    @Query("DELETE FROM message_reactions WHERE message_id = :messageId")
    suspend fun deleteReactionsFor(messageId: String): Int

    @Query("SELECT * FROM message_reactions WHERE message_id = :messageId")
    suspend fun getReactions(messageId: String): List<MessageReactionEntity>

    /** [reactorDid]'s reaction row on [messageId], a removal included, or null when it has none. */
    @Query("SELECT * FROM message_reactions WHERE message_id = :messageId AND reactor_did = :reactorDid")
    suspend fun getReaction(messageId: String, reactorDid: String): MessageReactionEntity?

    /** The reactions held on the messages of [conversationId]; a removal is no reaction and is left out. Emits again as one changes. */
    @Query(
        "SELECT message_reactions.* FROM message_reactions INNER JOIN messages ON messages.id = message_reactions.message_id " +
            "WHERE messages.conversation_id = :conversationId AND message_reactions.emoji IS NOT NULL " +
            "ORDER BY message_reactions.at ASC, message_reactions.reactor_did ASC",
    )
    fun observeReactions(conversationId: String): Flow<List<MessageReactionEntity>>

    /**
     * Files every reaction of ours on the messages of [conversationId] under [toReactorDid], as
     * [reassignSender] files our messages: after a rejoin the chat knows one DID as ours. A row
     * the new DID already holds on the same message stays and the old one is left as it is.
     */
    @Query(
        "UPDATE OR IGNORE message_reactions SET reactor_did = :toReactorDid WHERE reactor_did IN (:fromReactorDids) " +
            "AND message_id IN (SELECT id FROM messages WHERE conversation_id = :conversationId)",
    )
    suspend fun reassignReactor(conversationId: String, fromReactorDids: List<String>, toReactorDid: String): Int

    /**
     * Sets the text, the link preview, the mentions and the edit counter of [messageId], and nothing else: the
     * status, the time, the unread state and the lifetime stay as they are. Only for a row that is
     * whose last edit is older than [at], so an older edit never replaces a newer one.
     *
     * @return the number of rows changed: 1, or 0 when the edit does not apply.
     */
    @Query(
        "UPDATE messages SET content = :text, link_preview = :linkPreview, mentions = :mentions, edited_at = :at " +
            "WHERE id = :messageId AND (edited_at IS NULL OR edited_at < :at)",
    )
    suspend fun applyEdit(messageId: String, text: String, linkPreview: String?, mentions: String?, at: Long): Int

    /**
     * Records the pin frame of [by] with counter [at] on [messageId]: pinned until [until], or not
     * pinned when [until] is null; [by] stays the last actor after an unpin. Only for a row whose
     * last pin counter is older than [at], or equal with a smaller actor DID.
     *
     * @return the number of rows changed: 1, or 0 when the frame does not apply.
     */
    @Query(
        "UPDATE messages SET pinned_at = :at, pinned_until = :until, pinned_by = :by " +
            "WHERE id = :messageId AND (pinned_at IS NULL OR pinned_at < :at OR (pinned_at = :at AND pinned_by < :by))",
    )
    suspend fun applyPin(messageId: String, at: Long, until: Long?, by: String): Int

    /** Takes the pin off [messageId] and keeps its counter, for the pin the limit pushes out. */
    @Query("UPDATE messages SET pinned_until = NULL WHERE id = :messageId")
    suspend fun clearPin(messageId: String): Int

    /** The messages of [conversationId] pinned and not past their end at [now], oldest counter first. */
    @Query(
        "SELECT * FROM messages WHERE conversation_id = :conversationId AND pinned_until IS NOT NULL " +
            "AND (pinned_until = 0 OR pinned_until > :now) AND (expires_at IS NULL OR expires_at > :now) ORDER BY pinned_at ASC, wire_sender_id ASC, wire_id ASC",
    )
    suspend fun getActivePins(conversationId: String, now: Long): List<MessageEntity>

    /** The messages of [conversationId] that are pinned and not past their time, an ended pin included. Emits again as one changes. */
    @Query(
        "SELECT * FROM messages WHERE conversation_id = :conversationId AND pinned_until IS NOT NULL " +
            "AND (expires_at IS NULL OR expires_at > $SQL_NOW_MS) ORDER BY pinned_at DESC, wire_sender_id DESC, wire_id DESC",
    )
    fun observePinned(conversationId: String): Flow<List<MessageEntity>>

    /** The rows of [conversationId] that quote the message with the wire id [wireId]; the caller checks the quoted sender. */
    @Query("SELECT * FROM messages WHERE conversation_id = :conversationId AND reply_to_message_id = :wireId")
    suspend fun getQuotingRows(conversationId: String, wireId: String): List<MessageEntity>

    /** The rows of [conversationId] that carry a quote; the caller reads whom each one names. */
    @Query("SELECT * FROM messages WHERE conversation_id = :conversationId AND reply_quote IS NOT NULL")
    suspend fun getQuotingRowsOf(conversationId: String): List<MessageEntity>

    @Query("UPDATE messages SET reply_quote = :quote WHERE id = :messageId")
    suspend fun updateReplyQuote(messageId: String, quote: String?): Int

    /** The parked ops waiting for the message [targetSenderDid] sent as [targetWireId]. */
    @Query("SELECT * FROM message_pending_ops WHERE target_sender_did = :targetSenderDid AND target_wire_id = :targetWireId")
    suspend fun getPendingOpsFor(targetSenderDid: String, targetWireId: String): List<MessagePendingOpEntity>

    /** The stored messages an op is still parked for: those that were filed and not received. */
    @Query("SELECT * FROM messages WHERE EXISTS (SELECT 1 FROM message_pending_ops WHERE target_sender_did = messages.wire_sender_id AND target_wire_id = messages.wire_id)")
    suspend fun getMessagesWithPendingOps(): List<MessageEntity>

    /** The counter of the parked op with this key, or null when there is none. */
    @Query(
        "SELECT at FROM message_pending_ops WHERE target_sender_did = :targetSenderDid AND target_wire_id = :targetWireId " +
            "AND kind = :kind AND actor_did = :actorDid",
    )
    suspend fun pendingOpAt(targetSenderDid: String, targetWireId: String, kind: String, actorDid: String): Long?

    /** Writes a parked op over the one with its key; the caller has compared the counters. */
    @Upsert
    suspend fun upsertPendingOp(row: MessagePendingOpEntity)

    @Query("DELETE FROM message_pending_ops WHERE target_sender_did = :targetSenderDid AND target_wire_id = :targetWireId")
    suspend fun deletePendingOpsFor(targetSenderDid: String, targetWireId: String): Int

    @Query("SELECT COUNT(*) FROM message_pending_ops WHERE conversation_id = :conversationId AND actor_did = :actorDid")
    suspend fun countPendingOps(conversationId: String, actorDid: String): Int

    /** Drops the [count] oldest parked ops of [actorDid] in [conversationId], by arrival. */
    @Query(
        "DELETE FROM message_pending_ops WHERE rowid IN (SELECT rowid FROM message_pending_ops " +
            "WHERE conversation_id = :conversationId AND actor_did = :actorDid ORDER BY received_at ASC, rowid ASC LIMIT :count)",
    )
    suspend fun dropOldestPendingOps(conversationId: String, actorDid: String, count: Int): Int

    /** Removes the parked ops that arrived before [before]; returns how many. */
    @Query("DELETE FROM message_pending_ops WHERE received_at < :before")
    suspend fun prunePendingOps(before: Long): Int
}

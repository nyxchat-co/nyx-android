package com.nyx.nyxchat.data.local.database.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.local.database.SYNC_RELAYED_DELETE
import com.nyx.nyxchat.data.local.database.SYNC_RELAYED_STATE
import com.nyx.nyxchat.data.local.database.entity.AttachmentEntity
import com.nyx.nyxchat.data.local.database.entity.LinkPreviewThumbEntity
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.database.entity.MessageWithAttachments
import kotlinx.coroutines.flow.Flow

/**
 * Data Access Object for Message operations in the encrypted local database.
 *
 * Provides CRUD operations and queries for messages with proper indexing
 * for performance. All operations are suspend functions for async execution.
 */
@Dao
interface MessageDao :
    MessageRecipientQueries,
    MessageLifetimeQueries,
    MessageControlQueries {

    /**
     * Writes one of our own messages: inserts it, or, when a row with its id exists, updates that
     * row in place. Never for a message received from a peer: [insertNewMessage] is that write.
     *
     * An upsert rather than `INSERT OR REPLACE`: REPLACE deletes the old row before it inserts the
     * new one, and that delete would take the message's `attachments` rows, the only copies of
     * their keys, with it by the foreign key cascade.
     *
     * A row that collides on (`wire_sender_id`, `wire_id`) with another row is not inserted either: the
     * upsert reads that as a row to update by primary key and finds none with this id, so the
     * message is dropped without an error.
     */
    @Upsert
    suspend fun insertMessage(message: MessageEntity)

    /**
     * Inserts a message received from a peer, and throws [android.database.sqlite.SQLiteConstraintException]
     * when its (`wire_sender_id`, `wire_id`) is already stored or its id is taken. The caller checks the
     * pair ([findBySenderAndWireId]) in the same transaction, so the throw is a bug, never a replay.
     */
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertNewMessage(message: MessageEntity)

    /**
     * Writes multiple messages in a batch operation, each one like [insertMessage].
     */
    @Upsert
    suspend fun insertMessages(messages: List<MessageEntity>)

    /** The rows of [conversationId] with one of [messageIds], in no particular order; an id with no such row is absent. */
    @Query("SELECT * FROM messages WHERE conversation_id = :conversationId AND id IN (:messageIds)")
    suspend fun getMessagesByIds(conversationId: String, messageIds: List<String>): List<MessageEntity>

    /**
     * Delete a message from the database.
     */
    @Delete
    suspend fun deleteMessage(message: MessageEntity)

    /**
     * Get all messages for a conversation, ordered by timestamp.
     * Returns Flow for reactive updates.
     */
    /** The time of the oldest message the chat holds, or null when it holds none. */
    @Query("SELECT MIN(timestamp) FROM messages WHERE conversation_id = :conversationId")
    suspend fun oldestTimestamp(conversationId: String): Long?

    @Query("SELECT * FROM messages WHERE conversation_id = :conversationId ORDER BY timestamp ASC")
    fun getMessagesForConversation(conversationId: String): Flow<List<MessageEntity>>

    /**
     * The newest [limit] messages of a conversation with their attachment items, newest first.
     *
     * Ties on the timestamp are broken by id, so the cut is stable, and the order is the one the
     * `(conversation_id, timestamp, id)` index holds, so no sort runs. The caller reverses the rows
     * into display order. The Flow emits again when a message or an
     * item changes, and a window's cost does not grow with the history.
     * The attachment items are loaded for the window's rows only.
     */
    @Transaction
    @Query(
        "SELECT * FROM messages WHERE conversation_id = :conversationId " +
            "ORDER BY timestamp DESC, id DESC LIMIT :limit",
    )
    fun getMessagesWithAttachmentsForConversationWindow(conversationId: String, limit: Int): Flow<List<MessageWithAttachments>>

    /**
     * The message of the conversation that holds the attachment item [attachmentId], with its
     * items, or null when there is none. The viewer reads this rather than the chat's window, so
     * an item stays reachable however old its message is.
     */
    @Transaction
    @Query(
        "SELECT * FROM messages WHERE conversation_id = :conversationId " +
            "AND id = (SELECT message_id FROM attachments WHERE id = :attachmentId)",
    )
    fun getMessageHoldingAttachment(conversationId: String, attachmentId: String): Flow<MessageWithAttachments?>

    /**
     * How many messages of the conversation are newer than [messageId] in the display order
     * (timestamp, then id): 0 for the newest. Null when the conversation holds no such message,
     * so a deleted original is told from the newest one.
     */
    @Query(
        "SELECT CASE WHEN EXISTS (SELECT 1 FROM messages WHERE id = :messageId AND conversation_id = :conversationId) " +
            "THEN (SELECT COUNT(*) FROM messages m WHERE m.conversation_id = :conversationId AND " +
            "(m.timestamp > (SELECT timestamp FROM messages WHERE id = :messageId) OR " +
            "(m.timestamp = (SELECT timestamp FROM messages WHERE id = :messageId) AND m.id > :messageId))) " +
            "END",
    )
    suspend fun positionOf(conversationId: String, messageId: String): Int?

    /**
     * The id of the oldest message from someone else that is not read yet, in the display order, or
     * null when there is none. System lines are not messages to read.
     */
    @Query(
        "SELECT id FROM messages WHERE conversation_id = :conversationId AND sender_id <> :currentUserId " +
            "AND status <> 'READ' AND type <> 'SYSTEM' ORDER BY timestamp ASC, id ASC LIMIT 1",
    )
    suspend fun firstUnreadId(conversationId: String, currentUserId: String): String?

    /**
     * One page of the text a search can match, oldest first, starting after the message at
     * ([afterTimestamp], [afterId]): id, content and timestamp, with no attachment items. System
     * notices and messages past their expiry are left out. A keyset page, so a long history is scanned in bounded steps.
     */
    @Query(
        "SELECT id, content, timestamp FROM messages WHERE conversation_id = :conversationId " +
            "AND type != 'SYSTEM' AND (expires_at IS NULL OR expires_at > $SQL_NOW_MS) " +
            "AND (timestamp > :afterTimestamp OR (timestamp = :afterTimestamp AND id > :afterId)) " +
            "ORDER BY timestamp ASC, id ASC LIMIT :limit",
    )
    suspend fun getSearchablePage(conversationId: String, afterTimestamp: Long, afterId: String, limit: Int): List<SearchableMessageRow>

    /**
     * The messages of the conversation that carry one of [wireIds], as (local id, wire sender, wire
     * id). A quote names an original by the DID it travelled under and its wire id, and one older
     * than the chat's window is told from a deleted one by this; the caller matches the sender,
     * since two senders may hold the same wire id.
     */
    @Query("SELECT id, wire_sender_id AS senderId, wire_id AS wireId FROM messages WHERE conversation_id = :conversationId AND wire_id IN (:wireIds)")
    suspend fun resolveWireIds(conversationId: String, wireIds: List<String>): List<MessageRefRow>

    /** The wire ids of every message stored in [conversationId] under [authorDid], the ids a `message-delete` frame of that author could name. */
    @Query("SELECT wire_id FROM messages WHERE conversation_id = :conversationId AND wire_sender_id = :authorDid")
    suspend fun getWireIdsBy(conversationId: String, authorDid: String): List<String>

    /**
     * The blob ids of the items of our own messages in [conversationId] (a message of ours travels
     * under its local id), the blobs a delete of the conversation asks the mediator to drop.
     */
    @Query(
        "SELECT blob_id FROM attachments WHERE $DELETABLE_BLOB AND message_id IN " +
            "(SELECT id FROM messages WHERE conversation_id = :conversationId AND wire_id = id)",
    )
    suspend fun getOwnBlobIds(conversationId: String): List<String>

    /**
     * Get a specific message by its local id. Never with a value read from a frame: that is
     * [findBySenderAndWireId].
     */
    @Query("SELECT * FROM messages WHERE id = :messageId")
    suspend fun getMessageById(messageId: String): MessageEntity?

    /** When the newest message of [senderDid] that [conversationId] still holds was sent. */
    @Query("SELECT MAX(timestamp) FROM messages WHERE conversation_id = :conversationId AND sender_id = :senderDid")
    suspend fun lastMessageAt(conversationId: String, senderDid: String): Long?

    /**
     * The message that travelled under [senderDid] with [wireId], the identity a frame's id names;
     * null when there is none. Matches `wire_sender_id`, which [reassignSender] never moves, so a
     * peer's reference to one of our messages from before we joined a group again still finds it
     * by the DID it was sent from. [reassignWireSender] moves it, for a whistle organisation's new thread DID.
     */
    @Query("SELECT * FROM messages WHERE wire_sender_id = :senderDid AND wire_id = :wireId")
    suspend fun findBySenderAndWireId(senderDid: String, wireId: String): MessageEntity?

    /**
     * The thumbnail of a message's link preview, or null when it has none. A projection, so the
     * picture is read for the one bubble that draws it.
     */
    @Query("SELECT thumb FROM link_preview_thumbs WHERE message_id = :messageId")
    suspend fun thumbOf(messageId: String): ByteArray?

    /** Writes the thumbnail of [row]'s message, over the one it has. Call inside the transaction that writes the message. */
    @Upsert
    suspend fun insertThumb(row: LinkPreviewThumbEntity)

    /** Removes the thumbnail of [messageId], when a rewrite of the message has none. */
    @Query("DELETE FROM link_preview_thumbs WHERE message_id = :messageId")
    suspend fun deleteThumb(messageId: String)

    /**
     * Get the latest message for a conversation.
     * Used for showing last message in conversation list. A system line (a code, not text) is
     * never the preview, a message still scheduled is not one yet, and neither is a message whose time
     * has run out and that the sweep has not removed yet.
     */
    @Query(
        "SELECT * FROM messages WHERE conversation_id = :conversationId AND type <> 'SYSTEM' AND status <> 'SCHEDULED' " +
            "AND (expires_at IS NULL OR expires_at > $SQL_NOW_MS) ORDER BY timestamp DESC LIMIT 1",
    )
    suspend fun getLatestMessageForConversation(conversationId: String): MessageEntity?

    /**
     * Update message status (e.g., SENDING -> SENT -> DELIVERED -> READ). A message with a lifetime
     * whose clock has not started starts it when it reaches SENT, DELIVERED or READ: ours at the
     * send, which a delivery receipt that beat the send's own settle also is, and a received one
     * when it is read.
     */
    @Query(
        "UPDATE messages SET status = :status, expires_at = CASE WHEN expires_at IS NULL AND ttl_secs IS NOT NULL " +
            "AND :status IN ('SENT', 'DELIVERED', 'READ') " +
            "THEN $SQL_NOW_MS + ttl_secs * 1000 ELSE expires_at END WHERE id = :messageId",
    )
    suspend fun updateMessageStatus(messageId: String, status: String)

    /**
     * Moves a message to [to] only while its current status is one of [from] — a compare-and-set
     * in a single UPDATE statement.
     *
     * The send path and the `delivered` receipt path both write the same row from different
     * coroutines. Guarding each write with the status it expects is what lets a receipt that lands
     * mid-send stick: the send path settles only from `SENDING`, so it finds a `DELIVERED` row
     * already past it and leaves it there (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet").
     *
     * A failed scheduled message keeps the time it was scheduled for ([failScheduled]) so that the
     * outbox leaves it alone ([getFailedMessages]); a move to any other status, which is the user's
     * Retry, takes the time away.
     *
     * @return the number of rows moved: 1 when the row was in one of [from], 0 when it was
     *   anywhere else or does not exist.
     */
    @Query(
        "UPDATE messages SET status = :to, scheduled_at = NULL, expires_at = CASE WHEN expires_at IS NULL AND ttl_secs IS NOT NULL AND :to IN ('SENT', 'DELIVERED') " +
            "THEN $SQL_NOW_MS + ttl_secs * 1000 ELSE expires_at END WHERE id = :messageId AND status IN (:from)",
    )
    suspend fun transitionStatus(messageId: String, from: List<String>, to: String): Int

    /** Marks the message under [senderDid] and [wireId] as one our other device sent. */
    @Query("UPDATE messages SET from_sync = 1 WHERE wire_sender_id = :senderDid AND wire_id = :wireId")
    suspend fun markFromSync(senderDid: String, wireId: String): Int

    /**
     * Records [at] as the moment [messageId] left this device. [overwrite] is a send that settled
     * `SENT`, which is the latest attempt that did leave; without it only a row with no time takes
     * one, which a receipt that beat the settle does.
     */
    @Query("UPDATE messages SET sent_at = :at WHERE id = :messageId AND (:overwrite = 1 OR sent_at IS NULL)")
    suspend fun stampSentAt(messageId: String, at: Long, overwrite: Boolean)

    /**
     * Takes [messageId], a scheduled message, to `SENDING` at [at]: the time it is sent, which is
     * the row's time from now on, and the lifetime [ttlSecs] the chat gives a message sent now, whose
     * clock starts when the mediator takes it. The time it waited for goes in the same statement, so
     * the row is never `SENDING` with a schedule, nor scheduled with a time that passed. A
     * compare-and-set on `SCHEDULED`: of two sends of one row (the alarm and a "Send now"), one wins.
     *
     * @return 1 when this call claimed the row, 0 when it was in another status or does not exist
     */
    @Query(
        "UPDATE messages SET status = 'SENDING', timestamp = :at, scheduled_at = NULL, ttl_secs = :ttlSecs " +
            "WHERE id = :messageId AND status = 'SCHEDULED'",
    )
    suspend fun claimScheduled(messageId: String, at: Long, ttlSecs: Int?): Int

    /**
     * Moves the time [messageId]'s attachment items keep of their message (`message_timestamp`) to
     * [at]: the media screen reads its items by it. Called with [claimScheduled],
     * [rescheduleScheduled] and [failScheduled], in the same transaction.
     */
    @Query("UPDATE attachments SET message_timestamp = :at WHERE message_id = :messageId")
    suspend fun updateItemsMessageTimestamp(messageId: String, at: Long): Int

    /**
     * The scheduled messages whose time is at or before [now], in the order they were scheduled to
     * go, ties by id: the order the send path takes them in.
     */
    @Query("SELECT * FROM messages WHERE status = 'SCHEDULED' AND scheduled_at <= :now ORDER BY scheduled_at ASC, id ASC")
    suspend fun getDueScheduled(now: Long): List<MessageEntity>

    /**
     * The time of the next scheduled send, or null when nothing is scheduled. The Flow emits again
     * whenever a message is scheduled, moved, sent or deleted, which is what keeps the alarm on the
     * earliest time.
     */
    @Query("SELECT MIN(scheduled_at) FROM messages WHERE status = 'SCHEDULED'")
    fun observeNextScheduledAt(): Flow<Long?>

    /**
     * Moves [messageId], a scheduled message, to [at], its row time with it, so the bubble keeps its
     * place at the bottom of the chat in the new order. A compare-and-set on `SCHEDULED`.
     *
     * @return 1 when it moved, 0 when the message was sent, deleted or never scheduled
     */
    @Query("UPDATE messages SET scheduled_at = :at, timestamp = :at WHERE id = :messageId AND status = 'SCHEDULED'")
    suspend fun rescheduleScheduled(messageId: String, at: Long): Int

    /**
     * Replaces the text of [messageId], a scheduled message, and the link preview it carries
     * ([linkPreview], the stored JSON, or null for none). The edit is not marked: the message was
     * never sent. Its mentions go, since their offsets belong to the old text. A compare-and-set on `SCHEDULED`.
     *
     * @return 1 when it changed, 0 when the message was sent, deleted or never scheduled
     */
    @Query("UPDATE messages SET content = :text, link_preview = :linkPreview, mentions = NULL WHERE id = :messageId AND status = 'SCHEDULED'")
    suspend fun updateScheduledText(messageId: String, text: String, linkPreview: String?): Int

    /**
     * Deletes [messageId] while it is scheduled; its link preview thumbnail goes by the foreign key.
     * A message with attachment items is cancelled through the transfer layer, which takes its files.
     *
     * @return 1 when it went, 0 when the message was sent, deleted or never scheduled
     */
    @Query("DELETE FROM messages WHERE id = :messageId AND status = 'SCHEDULED'")
    suspend fun deleteScheduled(messageId: String): Int

    /**
     * Fails [messageId], a scheduled message whose attachment could not be prepared or whose chat
     * closed, at [now] at the latest: its time (still to come) would otherwise sit above everything
     * sent after it. It keeps its `scheduled_at`: a failed row with one is the user's to retry, and
     * the outbox leaves it out ([getFailedMessages]) so it does not go ahead of its time. A
     * compare-and-set on `SCHEDULED`.
     *
     * @return 1 when it failed, 0 when the message was in another status
     */
    @Query("UPDATE messages SET status = 'FAILED', timestamp = MIN(timestamp, :now) WHERE id = :messageId AND status = 'SCHEDULED'")
    suspend fun failScheduled(messageId: String, now: Long): Int

    /** The notes that have a reminder, which only the Note to self chat can set. */
    @Query("SELECT id, remind_at AS remindAt, repeat FROM messages WHERE remind_at IS NOT NULL")
    fun observeReminders(): Flow<List<ReminderRow>>

    /**
     * Sets the reminder of [messageId] when it is a message of the Note to self chat.
     *
     * @return 1 when it was set, 0 when the message is not such a note
     */
    @Query(
        "UPDATE messages SET remind_at = :at, repeat = :repeat WHERE id = :messageId AND type <> 'SYSTEM' " +
            "AND conversation_id IN (SELECT id FROM conversations WHERE type = 'NOTE_TO_SELF')",
    )
    suspend fun setReminder(messageId: String, at: Long, repeat: String): Int

    @Query("UPDATE messages SET remind_at = NULL, repeat = 'none' WHERE id = :messageId")
    suspend fun clearReminder(messageId: String)

    /**
     * Marks every message from someone else in a conversation read, whatever its age. Opening a
     * chat does this, so the unread count does not depend on how many messages the chat window holds.
     */
    @Query(
        "UPDATE messages SET status = 'READ', expires_at = CASE WHEN expires_at IS NULL AND ttl_secs IS NOT NULL " +
            "THEN $SQL_NOW_MS + ttl_secs * 1000 ELSE expires_at END " +
            "WHERE conversation_id = :conversationId AND sender_id <> :currentUserId AND status <> 'READ'",
    )
    suspend fun markIncomingAsRead(conversationId: String, currentUserId: String): Int

    /**
     * Mark all messages in a conversation as read.
     */
    @Query("UPDATE messages SET status = 'read' WHERE conversation_id = :conversationId AND status != 'read'")
    suspend fun markConversationAsRead(conversationId: String)

    /**
     * One page of messages for a text search, newest first, starting before the message at
     * ([beforeTimestamp], [beforeId]). A keyset page, so a long history is scanned in bounded steps.
     * The text is matched in Kotlin, not here: SQLite folds the case of ASCII letters only, so
     * neither `LIKE` nor `lower()` finds "Šta" with "šta", and `LIKE` reads `%` and `_` in the
     * query as wildcards. A `SYSTEM` line is left out: its content is a code, not text. So is a scheduled
     * message, which is not a message of the chat until it is sent.
     */
    @Query(
        "SELECT * FROM messages WHERE type <> 'SYSTEM' AND status <> 'SCHEDULED' " +
            "AND (expires_at IS NULL OR expires_at > $SQL_NOW_MS) AND (timestamp < :beforeTimestamp " +
            "OR (timestamp = :beforeTimestamp AND id < :beforeId)) " +
            "ORDER BY timestamp DESC, id DESC LIMIT :limit",
    )
    suspend fun getSearchPage(beforeTimestamp: Long, beforeId: String, limit: Int): List<MessageEntity>

    /**
     * Delete all messages for a conversation.
     * Used when deleting a conversation.
     */
    @Query("DELETE FROM messages WHERE conversation_id = :conversationId")
    suspend fun deleteMessagesForConversation(conversationId: String)

    /**
     * Refiles every message of [fromConversationId] under [toConversationId].
     *
     * Used when a leftover PENDING direct conversation is folded into the one that went ACTIVE
     * for the same peer, so a message routed into the leftover row is kept rather than deleted
     * with it. [toConversationId] must exist: the foreign key refuses the move otherwise.
     *
     * The copies queued for our other devices of the moved messages move with them, so what takes a
     * message later finds its copy.
     *
     * @return how many messages moved
     */
    @Transaction
    suspend fun moveMessagesToConversation(fromConversationId: String, toConversationId: String): Int {
        moveSyncCopiesToConversation(fromConversationId, toConversationId)
        return moveMessageRows(fromConversationId, toConversationId)
    }

    @Query("UPDATE messages SET conversation_id = :toConversationId WHERE conversation_id = :fromConversationId")
    suspend fun moveMessageRows(fromConversationId: String, toConversationId: String): Int

    @Query(
        "UPDATE sync_outbox SET item = json_set(item, '$.conv', :toConversationId) " +
            "WHERE json_extract(item, '$.conv') = :fromConversationId AND json_extract(item, '$.t') IN ('sent', 'recv')",
    )
    suspend fun moveSyncCopiesToConversation(fromConversationId: String, toConversationId: String): Int

    /** A peer's deletes waiting to be relayed to a linked device go with their chat, as its copies do ([deleteSyncCopiesIn]). */
    @Query("DELETE FROM sync_outbox WHERE $SYNC_RELAYED_DELETE AND json_extract(item, '$.conv') = :conversationId")
    suspend fun deleteRelayedDeletesIn(conversationId: String): Int

    /** What was passed on from a linked device about [conversationId] goes with it too ([SYNC_RELAYED_STATE]), and any picture chosen for it. */
    @Query("DELETE FROM sync_outbox WHERE (($SYNC_RELAYED_STATE) OR json_extract(item, '$.t') = 'picture') AND json_extract(item, '$.conv') = :conversationId")
    suspend fun deleteRelayedStateIn(conversationId: String): Int

    /**
     * Refiles the items of every message of [fromConversationId] under [toConversationId], the
     * copy of the message's conversation that `attachments` keeps. Called with
     * [moveMessagesToConversation], in the same transaction.
     *
     * @return how many items moved
     */
    @Query("UPDATE attachments SET conversation_id = :toConversationId WHERE conversation_id = :fromConversationId")
    suspend fun moveAttachmentsToConversation(fromConversationId: String, toConversationId: String): Int

    /**
     * Files every message of [conversationId] sent from one of [fromSenderIds] under
     * [toSenderId].
     *
     * Used when we join a group we left again: our messages from before the leave were sent from
     * the group DID we left from, and the new group DID is the one the conversation knows as ours.
     * Only `sender_id`, who the message is attributed to here, moves; `wire_sender_id` stays the
     * DID peers hold the message under.
     *
     * @return how many messages changed
     */
    @Query("UPDATE messages SET sender_id = :toSenderId WHERE conversation_id = :conversationId AND sender_id IN (:fromSenderIds)")
    suspend fun reassignSender(conversationId: String, fromSenderIds: List<String>, toSenderId: String): Int

    /**
     * Files every message of [conversationId] that travelled under [from] under [to], in both
     * columns: who the message is attributed to and the DID peers hold it under (`wire_sender_id`,
     * which an inbound frame's dedupe and a reference to it read).
     *
     * Used when a whistle's organisation moves its thread to a new DID (`docs/protocols/whistles.md`, "Handshake messages"):
     * what the organisation wrote under the old DID is the same thread's, and a resend of it from the
     * new DID must find it stored. [reassignSender] leaves `wire_sender_id` alone on purpose, since a
     * group rejoin keeps the DID peers know a message by; here the sender is the same party, so both move.
     *
     * @return how many messages changed
     */
    @Query("UPDATE messages SET sender_id = :to, wire_sender_id = :to WHERE conversation_id = :conversationId AND wire_sender_id = :from")
    suspend fun reassignWireSender(conversationId: String, from: String, to: String): Int

    /**
     * Files the tombstones of [conversationId] written under [from] under [to], so a message the
     * user deleted or let expire stays stopped when its resend comes from the new DID of a whistle's
     * organisation. A tombstone [to] already holds for the same id is kept and the old one stays.
     *
     * @return how many tombstones moved
     */
    @Query("UPDATE OR IGNORE message_tombstones SET sender_did = :to WHERE conversation_id = :conversationId AND sender_did = :from")
    suspend fun reassignTombstoneSender(conversationId: String, from: String, to: String): Int

    /**
     * Get messages that failed to send.
     * Used for retry functionality.
     *
     * A CLOSED conversation is left out: a closed whistle and a group we left take no new
     * messages, so their unsent messages stay FAILED rather than being replayed on every
     * reconnect only to be refused again.
     *
     * So is a group message older than our membership of its group: one that failed before we
     * left a group we have since joined again. It was written for the members of back then, and
     * replaying it would send it to the group as it is now, newcomers included.
     *
     * A deleted message is left out as well, here and in every replay query below: its content is
     * gone, and its peers are told to remove it by the control outbox instead.
     *
     * So is a scheduled message that failed before its time (`scheduled_at` still set,
     * [failScheduled]): replaying it would send it ahead of the time the user chose. Only the user's
     * Retry sends it, and sends it then.
     */
    @Query(
        """
        SELECT * FROM messages WHERE status = 'FAILED' AND scheduled_at IS NULL
        AND conversation_id NOT IN (SELECT id FROM conversations WHERE status = 'CLOSED')
        AND NOT EXISTS (
            SELECT 1 FROM group_members
            WHERE group_members.group_id = messages.conversation_id
            AND group_members.is_self = 1
            AND messages.timestamp < group_members.added_at
        )
        ORDER BY timestamp DESC
        """,
    )
    suspend fun getFailedMessages(): List<MessageEntity>

    /**
     * The ids [getFailedMessages] would list now, followed as they change: what tells the outbox
     * that a message failed while the connection holds, so it need not wait for the next one.
     */
    @Query(
        """
        SELECT id FROM messages WHERE status = 'FAILED'
        AND conversation_id NOT IN (SELECT id FROM conversations WHERE status = 'CLOSED')
        AND NOT EXISTS (
            SELECT 1 FROM group_members
            WHERE group_members.group_id = messages.conversation_id
            AND group_members.is_self = 1
            AND messages.timestamp < group_members.added_at
        )
        """,
    )
    fun observeFailedMessageIds(): Flow<List<String>>

    /**
     * Group messages of ours that reached somebody, `SENT` or `DELIVERED`, and still owe a copy to
     * a recipient who is a member now: a `FAILED` row in `message_recipients` whose DID is a member
     * of the message's group without `left_at` (`docs/protocols/groups.md`, "Reliability").
     *
     * A recipient who left keeps their `FAILED` row and no longer counts. A message sent before
     * v11 has no rows and is never listed. The CLOSED and pre-membership skips are those of
     * [getFailedMessages].
     */
    @Query(
        """
        SELECT * FROM messages WHERE status IN ('SENT', 'DELIVERED')
        AND EXISTS (
            SELECT 1 FROM message_recipients
            INNER JOIN group_members
                ON group_members.group_id = messages.conversation_id
                AND group_members.group_did = message_recipients.recipient_did
            WHERE message_recipients.message_id = messages.id
            AND message_recipients.status = 'FAILED'
            AND group_members.left_at IS NULL
        )
        AND conversation_id NOT IN (SELECT id FROM conversations WHERE status = 'CLOSED')
        AND NOT EXISTS (
            SELECT 1 FROM group_members
            WHERE group_members.group_id = messages.conversation_id
            AND group_members.is_self = 1
            AND messages.timestamp < group_members.added_at
        )
        ORDER BY timestamp DESC
        """,
    )
    suspend fun getMessagesWithFailedRecipients(): List<MessageEntity>

    /**
     * [getMessagesWithFailedRecipients] for direct chats: messages of ours that reached one device
     * of the peer, `SENT` or `DELIVERED`, with a `FAILED` copy owed to another. Whether that
     * device is still on the peer's list is for the caller to check.
     */
    @Query(
        """
        SELECT * FROM messages WHERE status IN ('SENT', 'DELIVERED')
        AND EXISTS (
            SELECT 1 FROM message_recipients
            WHERE message_recipients.message_id = messages.id
            AND message_recipients.status = 'FAILED'
        )
        AND conversation_id IN (SELECT id FROM conversations WHERE type = 'DIRECT' AND status != 'CLOSED')
        ORDER BY timestamp DESC
        """,
    )
    suspend fun getDirectMessagesWithFailedRecipients(): List<MessageEntity>

    /** The `type` of the conversation [messageId] is in, or null when the message or its conversation is gone. */
    @Query("SELECT conversations.type FROM conversations INNER JOIN messages ON messages.conversation_id = conversations.id WHERE messages.id = :messageId")
    suspend fun getConversationTypeOfMessage(messageId: String): String?

    /** How many messages each conversation holds. */
    @Query("SELECT conversation_id AS conversationId, COUNT(*) AS messageCount FROM messages GROUP BY conversation_id")
    suspend fun getMessageCounts(): List<ConversationMessageCount>

    /** The local files of the items of [conversationId]'s messages that [deleteClearableMessages] deletes, at [now]. */
    @Query(
        "SELECT * FROM attachments WHERE (local_file IS NOT NULL OR source_uri IS NOT NULL) AND message_id IN " +
            "(SELECT id FROM messages WHERE conversation_id = :conversationId AND $CLEARABLE_MESSAGE)",
    )
    suspend fun getClearableItems(conversationId: String, now: Long): List<AttachmentEntity>

    /** The messages of [conversationId] that [deleteClearableMessages] deletes, at [now]. */
    @Query("SELECT * FROM messages WHERE conversation_id = :conversationId AND $CLEARABLE_MESSAGE")
    suspend fun getClearableMessages(conversationId: String, now: Long): List<MessageEntity>

    /**
     * The `FAILED` messages of [conversationId] with items that a clear cancels rather than
     * deletes, so the blobs they uploaded are deleted on the mediator: not those with a recipient
     * copy still owed.
     */
    @Query(
        "SELECT id FROM messages WHERE conversation_id = :conversationId AND status = 'FAILED' " +
            "AND EXISTS (SELECT 1 FROM attachments WHERE attachments.message_id = messages.id) " +
            "AND $NO_OWED_RECIPIENT",
    )
    suspend fun getFailedMessageIdsWithItems(conversationId: String): List<String>

    /**
     * Deletes the messages of [conversationId] a clear removes: all but those still sending and
     * those whose whistle blob is still owed a delete on the mediator, at [now]. Their items go
     * with them by the foreign key. Returns how many it deleted.
     */
    @Query("DELETE FROM messages WHERE conversation_id = :conversationId AND $CLEARABLE_MESSAGE")
    suspend fun deleteClearableMessages(conversationId: String, now: Long): Int

    /** The local files of the items of the messages [deleteAutoDeletableMessages] deletes, at [now]. */
    @Query(
        "SELECT * FROM attachments WHERE (local_file IS NOT NULL OR source_uri IS NOT NULL) AND message_id IN " +
            "(SELECT id FROM messages WHERE $AUTO_DELETABLE_MESSAGE)",
    )
    suspend fun getAutoDeletableItems(before: Long, now: Long): List<AttachmentEntity>

    /** The messages [deleteAutoDeletableMessages] deletes, at [now]. */
    @Query("SELECT * FROM messages WHERE $AUTO_DELETABLE_MESSAGE")
    suspend fun getAutoDeletableMessages(before: Long, now: Long): List<MessageEntity>

    /**
     * Deletes the messages sent or received before [before] that auto-delete may take
     * ([AUTO_DELETABLE_MESSAGE]), at [now]. Returns how many it deleted.
     */
    @Query("DELETE FROM messages WHERE $AUTO_DELETABLE_MESSAGE")
    suspend fun deleteAutoDeletableMessages(before: Long, now: Long): Int

    /**
     * Marks what others sent in a conversation up to [until] read, as reading it on another device of
     * the account did, and those of [named] whatever their time. A timer that starts at read starts at [until], not now.
     */
    @Query(
        "UPDATE messages SET status = 'READ', expires_at = CASE WHEN expires_at IS NULL AND ttl_secs IS NOT NULL " +
            "THEN :until + ttl_secs * 1000 ELSE expires_at END " +
            "WHERE conversation_id = :conversationId AND sender_id <> :currentUserId AND status <> 'READ' AND (timestamp <= :until OR id IN (:named))",
    )
    suspend fun markIncomingAsReadUntil(conversationId: String, currentUserId: String, until: Long, named: List<String>): Int

    /** The message from someone else whose time is nearest to [at], at most [withinMs] from it; of two as near, the earlier one. */
    @Query(
        "SELECT id FROM messages WHERE conversation_id = :conversationId AND sender_id <> :currentUserId AND type <> 'SYSTEM' " +
            "AND timestamp BETWEEN :at - :withinMs AND :at + :withinMs ORDER BY ABS(timestamp - :at), timestamp LIMIT 1",
    )
    suspend fun nearestIncoming(conversationId: String, currentUserId: String, at: Long, withinMs: Long): String?

    /** Lowers [conversationId]'s unread count to the received messages it still holds that are not read; never raises it. */
    @Query(
        "UPDATE conversations SET unread_count = MIN(unread_count, " +
            "(SELECT COUNT(*) FROM messages WHERE messages.conversation_id = conversations.id AND messages.status NOT IN ('READ', 'SENT') AND messages.wire_id <> messages.id AND messages.from_sync = 0)) " +
            "WHERE id = :conversationId",
    )
    suspend fun clampUnreadCount(conversationId: String): Int

    /** Lowers each conversation's unread count to the received messages it still holds that are not read; never raises it. */
    @Query(
        "UPDATE conversations SET unread_count = MIN(unread_count, " +
            "(SELECT COUNT(*) FROM messages WHERE messages.conversation_id = conversations.id AND messages.status NOT IN ('READ', 'SENT') AND messages.wire_id <> messages.id AND messages.from_sync = 0))",
    )
    suspend fun clampUnreadCounts(): Int

    /** When we last wrote in [conversationId] from [ownDid], since [since], counting only what the mediator took; null for never. */
    @Query("SELECT MAX(timestamp) FROM messages WHERE conversation_id = :conversationId AND wire_sender_id = :ownDid AND status IN ('SENT', 'DELIVERED', 'READ') AND timestamp >= :since")
    suspend fun lastSentFrom(conversationId: String, ownDid: String, since: Long): Long?
}

/** A message's local id with its identity, `senderId` being the wire sender; see [MessageDao.resolveWireIds]. */
data class MessageRefRow(
    val id: String,
    val senderId: String,
    val wireId: String,
) {
    override fun toString(): String = "MessageRefRow(redacted)"
}

/** How many messages one conversation holds; see [MessageDao.getMessageCounts]. */
data class ConversationMessageCount(
    val conversationId: String,
    val messageCount: Int,
)

/** No recipient copy of the message is still owed: a group message's `SENDING` or `FAILED` row is a replay to come. */
internal const val NO_OWED_RECIPIENT = "NOT EXISTS (SELECT 1 FROM message_recipients WHERE message_recipients.message_id = messages.id " +
    "AND message_recipients.status IN ('SENDING', 'FAILED', 'AWAITING_SESSION'))"

/**
 * An item of a whistle source's own that the organisation can still fetch, so its blob may still
 * be owed a delete on the mediator: uploaded, no fetch report yet (`NONE` is none), and within what
 * the mediator keeps (`BLOB_RETENTION_MS` from the upload, or from the message when no upload time
 * is kept) at `:now`. A refused, expired or corrupt report ends it, and so does the blob's age: no
 * fetch or blob delete can follow, so nothing is left to keep the row for. Reads the `attachments`
 * and `messages` rows it is used under.
 */
internal const val WHISTLE_BLOB_FETCHABLE = "attachments.transfer_state = 'UPLOADED' " +
    "AND (attachments.peer_fetch_state IS NULL OR attachments.peer_fetch_state = 'NONE') " +
    "AND COALESCE(attachments.uploaded_at, messages.timestamp) > :now - ${AppConstants.Attachments.BLOB_RETENTION_MS} " +
    "AND messages.conversation_id IN (SELECT id FROM conversations WHERE type = 'WHISTLE')"

/**
 * The messages a clear takes: not one still sending or scheduled (a message that waits for its time is
 * not history, and the clear leaves it to be sent or deleted from its own menu), not a failed one with items (the clear
 * cancels those, which deletes their uploaded blobs), not one with a recipient copy still owed,
 * not one with an item whose whistle blob is still owed a delete on the mediator (deleting the row
 * would lose the debt), and not a whistle source's own item the organisation can still fetch
 * ([WHISTLE_BLOB_FETCHABLE]).
 */
internal const val CLEARABLE_MESSAGE = "status NOT IN ('SENDING', 'SCHEDULED') AND $NO_OWED_RECIPIENT " +
    "AND NOT (status = 'FAILED' AND EXISTS (SELECT 1 FROM attachments WHERE attachments.message_id = messages.id)) " +
    "AND NOT EXISTS (SELECT 1 FROM attachments WHERE attachments.message_id = messages.id AND attachments.peer_delete_state = 'PENDING') " +
    "AND NOT EXISTS (SELECT 1 FROM attachments WHERE attachments.message_id = messages.id AND $WHISTLE_BLOB_FETCHABLE)"

/**
 * The messages auto-delete takes: older than `:before`, and none of
 * - a message sending, scheduled or failed, with a recipient copy still owed, or with an item in transfer or failed;
 * - a `PENDING` whistle's messages, or a message whose whistle blob is owed a delete on the mediator;
 * - a message with a whistle source's own item the organisation can still fetch, as a clear keeps it ([WHISTLE_BLOB_FETCHABLE]);
 * - a `SYSTEM` message, which carries group and roster state the chat shows.
 */
internal const val AUTO_DELETABLE_MESSAGE = "timestamp < :before AND status NOT IN ('SENDING', 'FAILED', 'SCHEDULED') AND type <> 'SYSTEM' AND $NO_OWED_RECIPIENT " +
    "AND conversation_id NOT IN (SELECT id FROM conversations WHERE status = 'PENDING') " +
    "AND NOT EXISTS (SELECT 1 FROM attachments WHERE attachments.message_id = messages.id AND " +
    "(attachments.transfer_state IN ('PREPARING', 'ENCRYPTED', 'UPLOADING', 'DOWNLOADING', 'FAILED', 'EXPIRED_BEFORE_SENDING') " +
    "OR attachments.peer_delete_state = 'PENDING')) " +
    "AND NOT EXISTS (SELECT 1 FROM attachments WHERE attachments.message_id = messages.id AND $WHISTLE_BLOB_FETCHABLE)"

/** What a search reads of a message; see [MessageDao.getSearchableForConversation]. */
data class SearchableMessageRow(
    val id: String,
    val content: String,
    val timestamp: Long,
)

/**
 * The wall clock in epoch milliseconds, as SQLite reads it, for the statements that start a
 * message's countdown in the same write that moves its status: a send that settles and a chat that
 * is read. Whole seconds, which a lifetime of at least 30 s does not notice.
 */
internal const val SQL_NOW_MS = "(CAST(strftime('%s', 'now') AS INTEGER) * 1000)"

/**
 * A view-once message that was opened and still holds an item, none of them downloading. Reads the
 * `messages` row it is used under.
 */
internal const val VIEW_ONCE_OPENED_WITH_ITEMS = "view_once = 1 AND viewed_at IS NOT NULL " +
    "AND EXISTS (SELECT 1 FROM attachments WHERE attachments.message_id = messages.id) " +
    "AND NOT EXISTS (SELECT 1 FROM attachments WHERE attachments.message_id = messages.id AND attachments.transfer_state = 'DOWNLOADING')"

/**
 * A view-once message of ours of a direct or group chat that the mediator took, whose items are all
 * uploaded and with no recipient copy owed or waiting for a session. Reads the `messages` row it is
 * used under.
 */
internal const val VIEW_ONCE_SENT_AND_DONE = "view_once = 1 AND status IN ('SENT', 'DELIVERED') " +
    "AND conversation_id IN (SELECT id FROM conversations WHERE type IN ('DIRECT', 'GROUP')) " +
    "AND EXISTS (SELECT 1 FROM attachments WHERE attachments.message_id = messages.id) " +
    "AND NOT EXISTS (SELECT 1 FROM attachments WHERE attachments.message_id = messages.id AND attachments.transfer_state <> 'UPLOADED') " +
    "AND $NO_OWED_RECIPIENT " +
    "AND NOT EXISTS (SELECT 1 FROM message_recipients WHERE message_recipients.message_id = messages.id AND message_recipients.status = 'AWAITING_SESSION')"

/** What the reminder sync reads of a note. */
data class ReminderRow(val id: String, val remindAt: Long, val repeat: String)

package com.nyx.nyxchat.data.local.database.dao

import androidx.room.Query
import com.nyx.nyxchat.data.local.database.SYNC_COPY
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.database.entity.SyncOutboxEntity
import com.nyx.nyxchat.domain.model.Conversation
import kotlinx.coroutines.flow.Flow

/** How long a message that is still waiting to go out stays after its send, once its time has run out: 30 days, then it is deleted unsent. */
internal const val WAITING_GIVE_UP_MS = 30L * 24 * 60 * 60 * 1000

/**
 * When the sweep takes a row with a clock. A row still waiting to go out (`SENDING`, `FAILED`, or a
 * group message with a recipient copy that waits for a session) has been hidden since its time ran
 * out but is kept until it goes out, so that the peer still gets it; it is taken [WAITING_GIVE_UP_MS]
 * after its send at the latest. The send is the time the clock started at, `expires_at` less the
 * lifetime, which a message sent again as a new one keeps.
 */
internal const val SQL_DUE_AT = "(CASE WHEN status IN ('SENDING', 'FAILED') OR EXISTS (SELECT 1 FROM message_recipients " +
    "WHERE message_recipients.message_id = messages.id AND message_recipients.status = 'AWAITING_SESSION') " +
    "THEN expires_at + MAX(0, $WAITING_GIVE_UP_MS - COALESCE(ttl_secs, 0) * 1000) ELSE expires_at END)"

/**
 * The clocks of a message: when it expires, and the view-once messages that were opened.
 *
 * Part of [MessageDao], which extends it.
 */
interface MessageLifetimeQueries {
    /**
     * Starts the clock of each copy of our own message that was filed without one, from the send and never later than now.
     * A `SENT` message with a lifetime and no time is ours: a received one is never `SENT`, and starts its clock when read.
     * Rows waiting to go out keep the clock their send gives them.
     */
    @Query(
        "UPDATE messages SET expires_at = MIN(timestamp, $SQL_NOW_MS) + ttl_secs * 1000 WHERE expires_at IS NULL AND ttl_secs IS NOT NULL " +
            "AND (status = 'SENT' OR (from_sync = 1 AND status IN ('DELIVERED', 'READ'))) " +
            "AND conversation_id IN (SELECT id FROM conversations WHERE type IN ('DIRECT', 'GROUP')) " +
            "AND NOT EXISTS (SELECT 1 FROM message_recipients WHERE message_recipients.message_id = messages.id " +
            "AND message_recipients.status = 'AWAITING_SESSION')",
    )
    suspend fun startClocksOfSentCopies(): Int

    /**
     * The earliest time any message of a direct or group chat is due to go, or null when no clock
     * runs. It emits again whenever a message row changes, so a clock that starts (a send settles,
     * a chat is read) moves the next sweep.
     */
    @Query(
        "SELECT MIN($SQL_DUE_AT) FROM messages WHERE expires_at IS NOT NULL " +
            "AND conversation_id IN (SELECT id FROM conversations WHERE type IN ('DIRECT', 'GROUP'))",
    )
    fun observeNextExpiry(): Flow<Long?>

    /**
     * The earliest time still ahead at which a message of any chat runs out of time, or null when none does: when the chat and
     * its list hide a row that waits for the sweep. It emits again whenever a message row changes.
     */
    @Query("SELECT MIN(expires_at) FROM messages WHERE expires_at > $SQL_NOW_MS")
    fun observeNextClock(): Flow<Long?>

    /** The earliest time after [now] at which a message runs out of time, or null when none does. */
    @Query("SELECT MIN(expires_at) FROM messages WHERE expires_at > :now")
    suspend fun getNextClockAfter(now: Long): Long?

    /**
     * The messages of direct and group chats whose time ran out at [now], oldest first, at most
     * [limit]: not a whistle thread's or a note's, not one with an item still in transfer,
     * which the next sweep takes once the transfer ends, and not one still waiting to go out
     * ([SQL_DUE_AT]).
     */
    @Query(
        "SELECT * FROM messages WHERE expires_at IS NOT NULL AND $SQL_DUE_AT <= :now " +
            "AND conversation_id IN (SELECT id FROM conversations WHERE type IN ('DIRECT', 'GROUP')) " +
            "AND NOT EXISTS (SELECT 1 FROM attachments WHERE attachments.message_id = messages.id " +
            "AND attachments.transfer_state IN ('PREPARING', 'ENCRYPTED', 'UPLOADING', 'DOWNLOADING')) " +
            "ORDER BY expires_at ASC LIMIT :limit",
    )
    suspend fun getDueMessages(now: Long, limit: Int): List<MessageEntity>

    /** How many messages are past their time at [now] and held back by an item in transfer. */
    @Query(
        "SELECT COUNT(*) FROM messages WHERE expires_at IS NOT NULL AND $SQL_DUE_AT <= :now " +
            "AND conversation_id IN (SELECT id FROM conversations WHERE type IN ('DIRECT', 'GROUP')) " +
            "AND EXISTS (SELECT 1 FROM attachments WHERE attachments.message_id = messages.id " +
            "AND attachments.transfer_state IN ('PREPARING', 'ENCRYPTED', 'UPLOADING', 'DOWNLOADING'))",
    )
    suspend fun countHeldBack(now: Long): Int

    /**
     * Starts the clock of [messageId] at its send when it is left waiting for the other side: a
     * message with a lifetime and no time yet, still `SENDING`, goes at now plus its lifetime
     * whether or not it has gone out by then. A row that has a time keeps it.
     */
    @Query(
        "UPDATE messages SET expires_at = $SQL_NOW_MS + ttl_secs * 1000 WHERE id = :messageId " +
            "AND status = 'SENDING' AND expires_at IS NULL AND ttl_secs IS NOT NULL",
    )
    suspend fun startClockWhileWaiting(messageId: String): Int

    /** Deletes the row of [messageId]; its items, previews, recipients, thumbnail and reactions go with it by foreign key. */
    @Query("DELETE FROM messages WHERE id = :messageId")
    suspend fun deleteMessageById(messageId: String): Int

    /**
     * The copies queued for our other devices of the messages of [conversationId] sent as [wireIds], and of what was done to them
     * ([SYNC_COPY]), whoever wrote them: an id is its sender's choice, so the caller checks the author of each. Those of the note
     * to self are queued under the name every device knows it by.
     */
    @Query(
        "SELECT * FROM sync_outbox WHERE $SYNC_COPY AND json_extract(item, '$.conv') IN (:conversationId, '${Conversation.NOTE_TO_SELF_SYNC_ID}') AND (json_extract(item, '$.inner.id') IN (:wireIds) OR " +
            // The body of a relayed document is text, and names the message it acts on
            "(CASE WHEN json_valid(json_extract(item, '$.inner.body')) THEN json_extract(json_extract(item, '$.inner.body'), '$.id') END) IN (:wireIds))",
    )
    suspend fun syncCopiesNaming(conversationId: String, wireIds: List<String>): List<SyncOutboxEntity>

    @Query("DELETE FROM sync_outbox WHERE id IN (:ids)")
    suspend fun deleteSyncCopies(ids: List<Long>): Int

    /** The participants of [conversationId] as stored, to tell whether a message of it is one of ours. */
    @Query("SELECT participants FROM conversations WHERE id = :conversationId")
    suspend fun syncCopyParticipants(conversationId: String): String?

    /** Our own DID in the group [groupId], to tell the same. */
    @Query("SELECT group_did FROM group_members WHERE group_id = :groupId AND is_self = 1")
    suspend fun syncCopyOwnGroupDid(groupId: String): String?

    @Query("UPDATE sync_outbox SET item = :item WHERE id = :id")
    suspend fun rewriteSyncCopy(id: Long, item: String): Int

    /** Drops the queued copies of every message of [conversationId], which is deleted, and of what was done to them. */
    @Query("DELETE FROM sync_outbox WHERE $SYNC_COPY AND json_extract(item, '$.conv') = :conversationId")
    suspend fun deleteSyncCopiesIn(conversationId: String): Int

    /** Removes the control-outbox rows that name the message [senderDid] sent as [wireId], once it is gone. */
    @Query("DELETE FROM message_control_outbox WHERE target_sender_did = :senderDid AND target_wire_id = :wireId")
    suspend fun deleteControlOutboxFor(senderDid: String, wireId: String): Int

    /**
     * Removes the control-outbox rows that name the message [senderDid] sent as [wireId], except the
     * DELETE rows: they ask the peers to remove a message of ours, and stay owed until the mediator
     * ACKed them, whether or not the placeholder of that message is still here.
     */
    @Query("DELETE FROM message_control_outbox WHERE target_sender_did = :senderDid AND target_wire_id = :wireId AND kind <> 'DELETE'")
    suspend fun deleteControlOutboxExceptDeletesFor(senderDid: String, wireId: String): Int

    /**
     * The ids among [messageIds] of [conversationId] that hold a whistle blob still owed a delete
     * on the mediator, at [now]: an item whose gateway reported `fetched` and whose `blob-delete`
     * is not answered (`peer_delete_state` `PENDING`), or one the organisation can still fetch
     * ([WHISTLE_BLOB_FETCHABLE]). The row carries that debt, so a delete for me keeps it.
     */
    @Query(
        "SELECT messages.id FROM messages WHERE messages.conversation_id = :conversationId AND messages.id IN (:messageIds) " +
            "AND EXISTS (SELECT 1 FROM attachments WHERE attachments.message_id = messages.id " +
            "AND (attachments.peer_delete_state = 'PENDING' OR ($WHISTLE_BLOB_FETCHABLE)))",
    )
    suspend fun getIdsHoldingBlobDebt(conversationId: String, messageIds: List<String>, now: Long): List<String>

    /**
     * Sets [viewedAt] on a received view-once message, once: the compare-and-set that decides who
     * opens it. A message of our own never opens (it has the local id it travels under, which a
     * received one never has), and neither does a deleted one.
     *
     * @return 1 when this call is the open, 0 for a second open or a row that cannot open.
     */
    @Query(
        "UPDATE messages SET viewed_at = :viewedAt WHERE id = :messageId AND view_once = 1 AND viewed_at IS NULL " +
            "AND wire_id <> id",
    )
    suspend fun markViewed(messageId: String, viewedAt: Long): Int

    /** The received view-once messages that were opened and still hold an item, none of them downloading: what a close that never ran left behind. */
    @Query("SELECT id FROM messages WHERE $VIEW_ONCE_OPENED_WITH_ITEMS")
    suspend fun getOpenedViewOnceWithItems(): List<String>

    /**
     * Our own view-once messages of direct and group chats whose item has no use any more: the
     * mediator took the message and no recipient copy is owed or waits for a session. A received item
     * is never `UPLOADED`, which is what tells our message from one we were sent.
     */
    @Query("SELECT id FROM messages WHERE $VIEW_ONCE_SENT_AND_DONE")
    suspend fun getSentViewOnceReadyToConsume(): List<String>

    /** How many view-once messages hold an item that [getOpenedViewOnceWithItems] or [getSentViewOnceReadyToConsume] would name; emits again as it moves. */
    @Query("SELECT COUNT(*) FROM messages WHERE ($VIEW_ONCE_OPENED_WITH_ITEMS) OR ($VIEW_ONCE_SENT_AND_DONE)")
    fun observeViewOnceBacklog(): Flow<Int>

    /**
     * Clears the content of [messageId], a view-once message whose item was consumed: the row stays
     * as the "Opened" line.
     */
    @Query("UPDATE messages SET content = '' WHERE id = :messageId AND view_once = 1")
    suspend fun clearViewOnceContent(messageId: String): Int

    /**
     * Stamps the lifetime [ttlSecs] on [messageId] while its clock has not started and it has not
     * gone out, so a send that is built after the chat's setting changed carries the setting it
     * goes out with. A row that went out keeps the lifetime it went out with, none included: it
     * never starts a clock after that, so a lifetime written now would only make the peer's copy
     * run one that ours does not.
     */
    @Query(
        "UPDATE messages SET ttl_secs = :ttlSecs WHERE id = :messageId AND expires_at IS NULL " +
            "AND status NOT IN ('SENT', 'DELIVERED', 'READ')",
    )
    suspend fun stampLifetime(messageId: String, ttlSecs: Int?): Int
}

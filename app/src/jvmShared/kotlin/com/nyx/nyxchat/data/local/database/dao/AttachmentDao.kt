package com.nyx.nyxchat.data.local.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.nyx.nyxchat.data.local.database.entity.AttachmentEntity
import com.nyx.nyxchat.data.local.database.entity.AttachmentPreviewEntity
import kotlinx.coroutines.flow.Flow

/**
 * Of a row of `attachments`: the account may still ask the mediator to drop its blob, on the lane the chat has now. Not one
 * left to expire (`peer_delete_state` `DONE`), and not one uploaded before the chat's mailbox took it over: the account that
 * uploaded it is not the one that would ask, and the request would tie the two.
 */
internal const val DELETABLE_BLOB = "attachments.blob_id IS NOT NULL AND attachments.peer_delete_state IS NOT 'DONE' " +
    "AND attachments.message_timestamp > IFNULL((SELECT MAX(mb.confirmed_at) FROM mailboxes mb " +
    "WHERE mb.conversation = attachments.conversation_id AND mb.moves_to IS NULL AND mb.state = 'ACTIVE'), 0)"

/**
 * Data Access Object for the `attachments` and `attachment_previews` tables
 * (`docs/protocols/attachments.md`, "On the device").
 *
 * Rows go with their message: deleting a message, or a conversation through its messages, deletes
 * its items and their previews by the foreign key cascade. The message list reads items through
 * [MessageDao.getMessagesWithAttachmentsForConversationWindow], which leaves the key columns out.
 */
@Dao
interface AttachmentDao {

    /**
     * Inserts new items. Their message must exist, and each (message, item index) takes one row:
     * a second row for the same position fails, and so does an id that is already taken.
     */
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAttachments(attachments: List<AttachmentEntity>)

    /** Writes an item's preview, replacing the one it had. Its item must exist. */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPreview(preview: AttachmentPreviewEntity)

    /** One item, key columns included, or null when there is none with this id. */
    @Query("SELECT * FROM attachments WHERE id = :attachmentId")
    suspend fun getAttachment(attachmentId: String): AttachmentEntity?

    /** A message's items, key columns included, in item order. */
    @Query("SELECT * FROM attachments WHERE message_id = :messageId ORDER BY item_index ASC")
    suspend fun getAttachmentsForMessage(messageId: String): List<AttachmentEntity>

    /** An item's preview, or null when it has none. */
    @Query("SELECT * FROM attachment_previews WHERE attachment_id = :attachmentId")
    suspend fun getPreview(attachmentId: String): AttachmentPreviewEntity?

    /** The `PREPARING` items of [kind] still to be read from [sourceUri], in messages that are sending or scheduled. */
    @Query(
        """
        SELECT attachments.* FROM attachments
        INNER JOIN messages ON messages.id = attachments.message_id
        WHERE attachments.source_uri = :sourceUri AND attachments.kind = :kind
            AND attachments.transfer_state = 'PREPARING' AND messages.status IN ('SENDING', 'SCHEDULED')
        """,
    )
    suspend fun getPreparingFrom(sourceUri: String, kind: String): List<AttachmentEntity>

    /**
     * Every file name a row references under `noBackupFilesDir/attachments`: an item's own file,
     * and the copy an item is encrypted again from, which its `source_uri` names until then
     * (`docs/protocols/attachments.md`, "Lifetimes"). A picked source is a URI, with a scheme and so a `:`, and names no
     * file there. The orphan sweep deletes every other file there that no voice draft holds.
     */
    @Query(
        "SELECT local_file FROM attachments WHERE local_file IS NOT NULL " +
            "UNION ALL SELECT source_uri FROM attachments WHERE source_uri IS NOT NULL AND source_uri NOT LIKE '%:%'",
    )
    suspend fun getLocalFileNames(): List<String>

    /** The file names the items of [conversationId]'s messages reference, as [getLocalFileNames] reads them, for deleting them with it. */
    @Query(
        "SELECT local_file FROM attachments WHERE local_file IS NOT NULL " +
            "AND message_id IN (SELECT id FROM messages WHERE conversation_id = :conversationId) " +
            "UNION ALL SELECT source_uri FROM attachments WHERE source_uri IS NOT NULL AND source_uri NOT LIKE '%:%' " +
            "AND message_id IN (SELECT id FROM messages WHERE conversation_id = :conversationId)",
    )
    suspend fun getLocalFileNamesForConversation(conversationId: String): List<String>

    /**
     * The picked sources the items of [conversationId] are still to be encrypted from: URIs, with
     * a scheme and so a `:`, unlike this device's own copy. Encryption clears `source_uri`.
     */
    @Query(
        "SELECT source_uri FROM attachments WHERE source_uri IS NOT NULL AND source_uri LIKE '%:%' " +
            "AND message_id IN (SELECT id FROM messages WHERE conversation_id = :conversationId)",
    )
    suspend fun getPickedSourcesForConversation(conversationId: String): List<String>

    /** How many items [messageId] has: none for a text message. */
    @Query("SELECT COUNT(*) FROM attachments WHERE message_id = :messageId")
    suspend fun countForMessage(messageId: String): Int

    /**
     * The items in one of [states] of every `SENDING` message, the transfer queue
     * (`docs/protocols/attachments.md`, "On the device"): oldest message first, each message's items in item order.
     */
    @Query(
        "SELECT attachments.* FROM attachments INNER JOIN messages ON messages.id = attachments.message_id " +
            "WHERE messages.status = 'SENDING' AND attachments.transfer_state IN (:states) " +
            "ORDER BY messages.timestamp ASC, attachments.message_id ASC, attachments.item_index ASC",
    )
    suspend fun getItemsOfSendingMessages(states: List<String>): List<AttachmentEntity>

    /**
     * The items in one of [states] of every `SCHEDULED` message, oldest first, each message's items
     * in item order: what the preparation reads of a message that waits for its time. A scheduled
     * message's items are prepared and kept, never uploaded; its send moves it to `SENDING`, where
     * [getItemsOfSendingMessages] takes them.
     */
    @Query(
        "SELECT attachments.* FROM attachments INNER JOIN messages ON messages.id = attachments.message_id " +
            "WHERE messages.status = 'SCHEDULED' AND attachments.transfer_state IN (:states) " +
            "ORDER BY messages.timestamp ASC, attachments.message_id ASC, attachments.item_index ASC",
    )
    suspend fun getItemsOfScheduledMessages(states: List<String>): List<AttachmentEntity>

    /**
     * The items in one of [states], whatever their message's status: oldest message first, each
     * message's items in item order. The receiver's download queue (`docs/protocols/attachments.md`, "On the device").
     */
    @Query(
        "SELECT attachments.* FROM attachments INNER JOIN messages ON messages.id = attachments.message_id " +
            "WHERE attachments.transfer_state IN (:states) " +
            "ORDER BY messages.timestamp ASC, attachments.message_id ASC, attachments.item_index ASC",
    )
    suspend fun getItemsInStates(states: List<String>): List<AttachmentEntity>

    /**
     * The `FAILED` messages with an item in one of [states] whose blob was uploaded at or before
     * [uploadedBefore], by the local clock: the outbox replays past their window
     * (`docs/protocols/attachments.md`, "Lifetimes"). Each message once.
     */
    @Query(
        "SELECT DISTINCT attachments.message_id FROM attachments INNER JOIN messages ON messages.id = attachments.message_id " +
            "WHERE messages.status = 'FAILED' AND attachments.transfer_state IN (:states) AND attachments.blob_id IS NOT NULL " +
            "AND attachments.uploaded_at IS NOT NULL AND attachments.uploaded_at <= :uploadedBefore",
    )
    suspend fun getFailedMessagesUploadedBefore(uploadedBefore: Long, states: List<String>): List<String>

    /** Deletes the previews of [messageId]'s items; [deleteForMessage] would take them by the foreign key as well. */
    @Query("DELETE FROM attachment_previews WHERE attachment_id IN (SELECT id FROM attachments WHERE message_id = :messageId)")
    suspend fun deletePreviewsForMessage(messageId: String): Int

    /** Deletes [messageId]'s items and keeps the message; returns how many went. */
    @Query("DELETE FROM attachments WHERE message_id = :messageId")
    suspend fun deleteForMessage(messageId: String): Int

    /** The items of [blobId] in one of [states], other than [excludedId]: what this device already holds of a blob. */
    @Query("SELECT * FROM attachments WHERE blob_id = :blobId AND transfer_state IN (:states) AND id != :excludedId")
    suspend fun getItemsOfBlob(blobId: String, states: List<String>, excludedId: String): List<AttachmentEntity>

    /** Writes an item's row as it now is; a row deleted meanwhile stays deleted. */
    @Update
    suspend fun updateAttachment(attachment: AttachmentEntity): Int

    /** Moves [messageId]'s items in one of [from] to [to], by compare-and-set; returns how many moved. */
    @Query("UPDATE attachments SET transfer_state = :to WHERE message_id = :messageId AND transfer_state IN (:from)")
    suspend fun transitionItems(messageId: String, from: List<String>, to: String): Int

    /** Moves the item [attachmentId] from one of [from] to [to], by compare-and-set; returns 1 when it moved. */
    @Query("UPDATE attachments SET transfer_state = :to WHERE id = :attachmentId AND transfer_state IN (:from)")
    suspend fun transitionItem(attachmentId: String, from: List<String>, to: String): Int

    /**
     * Records what the organisation's gateway reported for item [itemIndex] of [messageId]
     * (`fetch-status`, `docs/protocols/attachments.md`, "`delivered` and `fetch-status`"), once: only an item with no report yet moves, so a
     * repeat changes nothing. An item that moves to `FETCHED` with a blob id has its blob marked for
     * deletion (`peer_delete_state` `PENDING`) in the same statement. Returns 1 when it moved.
     */
    @Query(
        "UPDATE attachments SET peer_fetch_state = :state, " +
            "peer_delete_state = CASE WHEN :state = 'FETCHED' AND blob_id IS NOT NULL THEN 'PENDING' ELSE peer_delete_state END " +
            "WHERE message_id = :messageId AND item_index = :itemIndex AND (peer_fetch_state IS NULL OR peer_fetch_state = 'NONE')",
    )
    suspend fun setPeerFetchState(messageId: String, itemIndex: Int, state: String): Int

    /** The blobs of [messageId] the account may still ask the mediator to drop ([DELETABLE_BLOB]). */
    @Query("SELECT blob_id FROM attachments WHERE message_id = :messageId AND $DELETABLE_BLOB ORDER BY item_index")
    suspend fun getDeletableBlobIds(messageId: String): List<String>

    /** The items whose `peer_delete_state` is [state], oldest message first, each message's items in item order. */
    @Query(
        "SELECT attachments.* FROM attachments INNER JOIN messages ON messages.id = attachments.message_id " +
            "WHERE attachments.peer_delete_state = :state " +
            "ORDER BY messages.timestamp ASC, attachments.message_id ASC, attachments.item_index ASC",
    )
    suspend fun getItemsInDeleteState(state: String): List<AttachmentEntity>

    /** Moves [attachmentId]'s `peer_delete_state` from [from] to [to], by compare-and-set; returns 1 when it moved. */
    @Query("UPDATE attachments SET peer_delete_state = :to WHERE id = :attachmentId AND peer_delete_state = :from")
    suspend fun transitionDeleteState(attachmentId: String, from: String, to: String): Int

    /** Whether [senderDid] has an item of [kind] in [conversationId], in any state. */
    @Query(
        "SELECT EXISTS(SELECT 1 FROM attachments INNER JOIN messages ON messages.id = attachments.message_id " +
            "WHERE messages.conversation_id = :conversationId AND messages.sender_id = :senderDid AND attachments.kind = :kind)",
    )
    suspend fun hasItemOfKindFrom(conversationId: String, senderDid: String, kind: String): Boolean

    /**
     * Every local file an item names, with the conversation of its message, for what each chat
     * takes on disk. The ciphertext's real length is read from the file, not from `padded_size`,
     * which leaves out the envelope and a `.part`.
     */
    @Query(
        "SELECT messages.conversation_id AS conversationId, attachments.local_file AS localFile FROM attachments " +
            "INNER JOIN messages ON messages.id = attachments.message_id WHERE attachments.local_file IS NOT NULL",
    )
    suspend fun getLocalFilesByConversation(): List<ConversationFileRow>

    /**
     * The finished items of messages sent or received before [before] (of [conversationId] only,
     * when it is not null) whose files can be taken off the phone: they are in one of [states],
     * and no whistle blob is still owed a delete on the mediator (`peer_delete_state` `PENDING`).
     * An item with no blob (a note to self) is taken too and ends `EXPIRED`. Items of a message still
     * sending or failed stay, and so does a whistle source's own item the organisation can still
     * fetch at [now] ([WHISTLE_BLOB_FETCHABLE]): moving it to `EXPIRED` would take away the state that
     * a clear keeps the row by ([CLEARABLE_MESSAGE]).
     */
    @Query(
        "SELECT attachments.id AS id, attachments.local_file AS localFile, attachments.transfer_state AS transferState, " +
            "attachments.uploaded_at AS uploadedAt, messages.timestamp AS messageTimestamp, " +
            "(attachments.blob_id IS NOT NULL AND attachments.blob_key IS NOT NULL AND attachments.digest IS NOT NULL) AS hasBlob " +
            "FROM attachments INNER JOIN messages ON messages.id = attachments.message_id " +
            "WHERE attachments.local_file IS NOT NULL AND attachments.transfer_state IN (:states) " +
            "AND (attachments.peer_delete_state IS NULL OR attachments.peer_delete_state <> 'PENDING') " +
            "AND NOT ($WHISTLE_BLOB_FETCHABLE) " +
            "AND messages.timestamp < :before AND messages.status NOT IN ('SENDING', 'FAILED', 'SCHEDULED') " +
            "AND NOT EXISTS (SELECT 1 FROM message_recipients WHERE message_recipients.message_id = messages.id AND message_recipients.status IN ('SENDING', 'FAILED', 'AWAITING_SESSION')) " +
            "AND (:conversationId IS NULL OR messages.conversation_id = :conversationId)",
    )
    suspend fun getRemovableMedia(before: Long, states: List<String>, conversationId: String?, now: Long): List<RemovableMediaRow>

    /**
     * Takes [attachmentId]'s file out of its row and moves the item to [to]: `REMOTE` for a
     * received item the mediator still holds, so a tap downloads it again (the blob key stays), and
     * `EXPIRED` ("no longer available") for the rest. By compare-and-set on the file name and
     * the state, so an item that moved meanwhile is left alone. Returns 1 when it moved. Without [keepBlob] (no key or digest to fetch it by) the blob id goes too.
     */
    @Query(
        "UPDATE attachments SET transfer_state = :to, local_file = NULL, transferred_bytes = 0, " +
            "blob_id = CASE WHEN :keepBlob THEN blob_id ELSE NULL END " +
            "WHERE id = :attachmentId AND local_file = :localFile AND transfer_state IN (:from)",
    )
    suspend fun markMediaRemoved(attachmentId: String, localFile: String, from: List<String>, to: String, keepBlob: Boolean): Int

    /**
     * The newest [limit] pictures and videos of [conversationId] that its Media tab lists
     * ([MEDIA_ITEMS_SQL]), newest message first and each message's items in item order. The Flow
     * emits again when a message or an item changes (Room re-reads on any write to either table);
     * the read itself stops at the limit's last match, by the index of `attachments`. A message
     * whose time ran out at [now], one deleted for everyone and a view-once one are not in it.
     */
    @Query(MEDIA_ITEMS_SQL)
    fun observeMediaItems(conversationId: String, now: Long, limit: Int): Flow<List<ConversationItemRow>>

    /**
     * The newest [limit] files of [conversationId] that its Files tab lists ([FILE_ITEMS_SQL]),
     * in the order and with the exclusions of [observeMediaItems].
     */
    @Query(FILE_ITEMS_SQL)
    fun observeFileItems(conversationId: String, now: Long, limit: Int): Flow<List<ConversationItemRow>>

    /**
     * The newest [limit] messages of [conversationId] whose text may hold a web link
     * ([LINK_MESSAGES_SQL]): the candidates the Links tab reads its links out of, in the order and
     * with the exclusions of [observeMediaItems].
     */
    @Query(LINK_MESSAGES_SQL)
    fun observeLinkMessages(conversationId: String, now: Long, limit: Int): Flow<List<LinkMessageRow>>
}

/** An item [AttachmentDao.getRemovableMedia] may take off the phone, with the time of its message. */
data class RemovableMediaRow(
    val id: String,
    val localFile: String?,
    val transferState: String,
    val uploadedAt: Long?,
    val messageTimestamp: Long,
    /** The blob id, key and digest are kept, so the item can be fetched again. */
    val hasBlob: Boolean,
)

/** A local file name and the conversation that owns it; see [AttachmentDao.getLocalFilesByConversation]. */
data class ConversationFileRow(
    val conversationId: String,
    val localFile: String,
)

/**
 * An item the Media or Files tab lists, with the columns of its message that the tab needs: the
 * display columns of `attachments` as [com.nyx.nyxchat.data.local.database.entity.AttachmentSummary]
 * reads them, and the message's time, sender, status and `expires_at`. The blob key, the digest, the
 * blob id and the file names stay out. [toString] leaves out the file name.
 */
data class ConversationItemRow(
    val id: String,
    val messageId: String,
    val itemIndex: Int,
    val kind: String,
    val mediaType: String,
    val sniffedType: String?,
    val filename: String?,
    val size: Long,
    val width: Int?,
    val height: Int?,
    val durationMs: Long?,
    val transferState: String,
    val transferredBytes: Long,
    val peerFetchState: String?,
    val timestamp: Long,
    val senderId: String,
    val messageStatus: String,
    val expiresAt: Long?,
) {
    override fun toString(): String = "ConversationItemRow(itemIndex=$itemIndex, kind=$kind, transferState=$transferState)"
}

/** A message the Links tab reads links out of; see [AttachmentDao.observeLinkMessages]. [toString] leaves out the text. */
data class LinkMessageRow(
    val id: String,
    val content: String,
    val timestamp: Long,
    val expiresAt: Long?,
    val linkPreview: String?,
) {
    override fun toString(): String = "LinkMessageRow(hasPreview=${linkPreview != null})"
}

/**
 * The messages a conversation's media screen lists items of: not view
 * once (such an item opens once, from its bubble, and is never listed), not one that is only
 * scheduled (it is not sent yet) or failed to send (the other side never got it), and not past
 * its time at
 * `:now` (a message the sweep has not reached yet, or one held back by a transfer, is as good as
 * gone). Reads the `messages` row it is used under.
 */
internal const val LISTED_MESSAGE = "messages.view_once = 0 AND messages.status NOT IN ('SCHEDULED', 'FAILED') " +
    "AND (messages.expires_at IS NULL OR messages.expires_at > :now)"

/**
 * Whether bytes sniffed as the type an `attachments` row names still fit the kind it claims: the
 * SQL form of `fitsKind` (`AttachmentUi.kt`), true while nothing was sniffed. An item that does not fit
 * is shown as a file card, so the Files tab takes it and the Media tab leaves it.
 */
private const val IMAGE_FITS = "(attachments.sniffed_type IS NULL OR " +
    "(attachments.sniffed_type IN ('image/jpeg', 'image/png') AND attachments.media_type = attachments.sniffed_type) OR " +
    "(attachments.sniffed_type = 'image/gif' AND attachments.media_type = 'image/gif') OR " +
    "(attachments.sniffed_type = 'image/webp' AND attachments.media_type = 'image/webp') OR " +
    "(attachments.sniffed_type = 'image/png' AND attachments.media_type = 'image/apng'))"
private const val VIDEO_FITS = "(attachments.sniffed_type IS NULL OR " +
    "(attachments.sniffed_type = 'video/mp4' AND attachments.media_type = 'video/mp4'))"
private const val VOICE_FITS = "(attachments.sniffed_type IS NULL OR " +
    "(attachments.sniffed_type IN ('video/mp4', 'audio/mp4') AND attachments.media_type = 'audio/mp4'))"

/** A picture or a video that is shown as one: its kind, and bytes that fit it. */
internal const val MEDIA_ITEM = "((attachments.kind = 'IMAGE' AND $IMAGE_FITS) OR (attachments.kind = 'VIDEO' AND $VIDEO_FITS))"

/**
 * A file as the chat shows it: any kind but the three that have a tile of their own, which an
 * unknown kind reads as, and a picture, video or voice note whose bytes do not fit its kind. A voice
 * note that fits is neither media nor a file.
 */
internal const val FILE_ITEM = "(NOT $MEDIA_ITEM AND NOT (attachments.kind = 'VOICE' AND $VOICE_FITS))"

private const val CONVERSATION_ITEM_COLUMNS = "attachments.id AS id, attachments.message_id AS messageId, attachments.item_index AS itemIndex, " +
    "attachments.kind AS kind, attachments.media_type AS mediaType, attachments.sniffed_type AS sniffedType, " +
    "attachments.filename AS filename, attachments.size AS size, attachments.width AS width, attachments.height AS height, " +
    "attachments.duration_ms AS durationMs, attachments.transfer_state AS transferState, " +
    "attachments.transferred_bytes AS transferredBytes, attachments.peer_fetch_state AS peerFetchState, " +
    "messages.timestamp AS timestamp, messages.sender_id AS senderId, messages.status AS messageStatus, " +
    "messages.expires_at AS expiresAt"

/**
 * The items of one conversation that a tab lists, newest message first. They are read from
 * `attachments` by its `(conversation_id, message_timestamp DESC, message_id DESC, item_index)`
 * index, whose order is the order asked for, so there is no sort and a limit stops the read: the
 * rows read are the conversation's items up to the limit's last match, however many text messages
 * the conversation holds. Each item's message is then found by its primary key, for the columns
 * that tell a listed message from one that is not. `CROSS JOIN` keeps the order of the loops,
 * since the planner has no statistics to choose by.
 */
private const val ITEMS_FROM = "FROM attachments CROSS JOIN messages ON messages.id = attachments.message_id " +
    "WHERE attachments.conversation_id = :conversationId AND $LISTED_MESSAGE AND "
private const val ITEMS_ORDER = " ORDER BY attachments.message_timestamp DESC, attachments.message_id DESC, attachments.item_index ASC LIMIT :limit"

/** The Media tab's query: [MEDIA_ITEM]s of the conversation. */
internal const val MEDIA_ITEMS_SQL = "SELECT $CONVERSATION_ITEM_COLUMNS $ITEMS_FROM$MEDIA_ITEM$ITEMS_ORDER"

/** The Files tab's query: [FILE_ITEM]s of the conversation. */
internal const val FILE_ITEMS_SQL = "SELECT $CONVERSATION_ITEM_COLUMNS $ITEMS_FROM$FILE_ITEM$ITEMS_ORDER"

/**
 * The Links tab's query: the messages of the conversation whose text can hold a link, which the
 * detector then finds in. A web link has a `://` or a dot in it, so no message without one is read;
 * a system line is the device's own text and never a message of the conversation's people. Read by
 * the same index and in the same order as the items, with no sort.
 */
internal const val LINK_MESSAGES_SQL = "SELECT messages.id AS id, messages.content AS content, messages.timestamp AS timestamp, " +
    "messages.expires_at AS expiresAt, messages.link_preview AS linkPreview FROM messages " +
    "WHERE messages.conversation_id = :conversationId AND messages.type <> 'SYSTEM' AND $LISTED_MESSAGE " +
    "AND (messages.content LIKE '%://%' OR messages.content LIKE '%.%') " +
    "ORDER BY messages.timestamp DESC, messages.id DESC LIMIT :limit"

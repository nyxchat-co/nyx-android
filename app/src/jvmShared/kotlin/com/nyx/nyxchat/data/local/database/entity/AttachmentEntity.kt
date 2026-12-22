package com.nyx.nyxchat.data.local.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One item of an attachment message (`docs/protocols/attachments.md`, "On the device"), added in v7.
 *
 * The row holds the item's only copy of its blob key and digest, so it lives exactly as long as
 * its message: the foreign key deletes it with the message, and with the conversation through the
 * message. The ciphertext itself is a file under `noBackupFilesDir/attachments`, named by
 * [localFile]; a file no row names is deleted by the orphan sweep.
 *
 * The (`message_id`, `item_index`) uniqueness is a unique index rather than an inline `UNIQUE`,
 * because Room validates the indices it created against the entity and an inline constraint makes
 * an index it does not know. The same index serves lookups by message, so there is no separate
 * `message_id` index.
 *
 * [conversationId] and [messageTimestamp] repeat the message's own, which never change for a
 * message (a resend is a new message with its own rows), so a conversation's media screen reads its
 * items newest first by the `(conversation_id, message_timestamp DESC, message_id DESC, item_index)`
 * index alone and stops at its limit, however many text messages lie between the items. Folding one
 * conversation into another moves the rows with the messages ([com.nyx.nyxchat.data.local.database.dao.MessageDao.moveAttachmentsToConversation]).
 *
 * Enum columns hold the enum's name: [kind] an `AttachmentKind`, [transferState] a
 * `TransferState`, [peerFetchState] a `PeerFetchState`, [peerDeleteState] a `PeerDeleteState`.
 *
 * [equals] compares the byte columns by content, and [toString] leaves out the blob id, the key,
 * the digest, the upload session, the source URI and the file names, so a row never leaks them
 * into a log.
 */
@Entity(
    tableName = "attachments",
    foreignKeys = [
        ForeignKey(
            entity = MessageEntity::class,
            parentColumns = ["id"],
            childColumns = ["message_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["message_id", "item_index"], unique = true),
        Index(value = ["blob_id"]),
        Index(
            value = ["conversation_id", "message_timestamp", "message_id", "item_index"],
            orders = [Index.Order.ASC, Index.Order.DESC, Index.Order.DESC, Index.Order.ASC],
        ),
    ],
)
data class AttachmentEntity(
    /** A local UUID, never the blob id. */
    @PrimaryKey
    val id: String,

    @ColumnInfo(name = "message_id")
    val messageId: String,

    /** The message's conversation. */
    @ColumnInfo(name = "conversation_id")
    val conversationId: String,

    /** The message's timestamp, epoch millis. */
    @ColumnInfo(name = "message_timestamp")
    val messageTimestamp: Long,

    /** The item's position in its descriptor, from 0. */
    @ColumnInfo(name = "item_index")
    val itemIndex: Int,

    @ColumnInfo(name = "kind")
    val kind: String,

    /** The media type the descriptor claims. */
    @ColumnInfo(name = "media_type")
    val mediaType: String,

    /** The media type the decrypted bytes were recognised as; null until they were sniffed. */
    @ColumnInfo(name = "sniffed_type")
    val sniffedType: String? = null,

    /** A sanitised display name, files only. */
    @ColumnInfo(name = "filename")
    val filename: String? = null,

    /** The true plaintext length. */
    @ColumnInfo(name = "size")
    val size: Long,

    @ColumnInfo(name = "padded_size")
    val paddedSize: Long,

    @ColumnInfo(name = "width")
    val width: Int? = null,

    @ColumnInfo(name = "height")
    val height: Int? = null,

    @ColumnInfo(name = "duration_ms")
    val durationMs: Long? = null,

    /** The mediator-minted blob id; null on the sender until the upload grant. */
    @ColumnInfo(name = "blob_id")
    val blobId: String? = null,

    /**
     * `K`, the 32-byte `nyx-blob-1` key. On a `PREPARING` item encrypted again from this device's
     * own copy, the copy's key, until the item is `ENCRYPTED` under a fresh one.
     */
    @ColumnInfo(name = "blob_key")
    val blobKey: ByteArray? = null,

    /** SHA-256 of the whole uploaded object, 32 bytes. */
    @ColumnInfo(name = "digest")
    val digest: ByteArray? = null,

    /** The ciphertext's file name under `noBackupFilesDir/attachments`. */
    @ColumnInfo(name = "local_file")
    val localFile: String? = null,

    /**
     * What the item is prepared from, kept until it is encrypted: the persisted picker URI,
     * or, for an item of a message sent again past its replay window, the file name of this
     * device's own copy of the item it replaces.
     */
    @ColumnInfo(name = "source_uri")
    val sourceUri: String? = null,

    @ColumnInfo(name = "transfer_state")
    val transferState: String,

    @ColumnInfo(name = "transferred_bytes", defaultValue = "0")
    val transferredBytes: Long = 0,

    /** The upload session or relay handle, so an upload resumes. */
    @ColumnInfo(name = "upload_url")
    val uploadUrl: String? = null,

    /** When the upload finished, on the local clock; local use only. */
    @ColumnInfo(name = "uploaded_at")
    val uploadedAt: Long? = null,

    /** Whistle threads only; null everywhere else. */
    @ColumnInfo(name = "peer_fetch_state")
    val peerFetchState: String? = null,

    /**
     * Whistle threads only, added in v8: whether this item's blob is still to delete on the
     * mediator once the gateway fetched it (`PENDING`), or was (`DONE`); null, as everywhere else,
     * when nothing is owed.
     */
    @ColumnInfo(name = "peer_delete_state")
    val peerDeleteState: String? = null,
) {
    override fun equals(other: Any?): Boolean = this === other ||
        other is AttachmentEntity &&
        id == other.id &&
        messageId == other.messageId &&
        conversationId == other.conversationId &&
        messageTimestamp == other.messageTimestamp &&
        itemIndex == other.itemIndex &&
        kind == other.kind &&
        mediaType == other.mediaType &&
        sniffedType == other.sniffedType &&
        filename == other.filename &&
        size == other.size &&
        paddedSize == other.paddedSize &&
        width == other.width &&
        height == other.height &&
        durationMs == other.durationMs &&
        blobId == other.blobId &&
        blobKey.contentEquals(other.blobKey) &&
        digest.contentEquals(other.digest) &&
        localFile == other.localFile &&
        sourceUri == other.sourceUri &&
        transferState == other.transferState &&
        transferredBytes == other.transferredBytes &&
        uploadUrl == other.uploadUrl &&
        uploadedAt == other.uploadedAt &&
        peerFetchState == other.peerFetchState &&
        peerDeleteState == other.peerDeleteState

    override fun hashCode(): Int = id.hashCode()

    override fun toString(): String = "AttachmentEntity(id=$id, itemIndex=$itemIndex, kind=$kind, mediaType=$mediaType, " +
        "size=$size, paddedSize=$paddedSize, transferState=$transferState, transferredBytes=$transferredBytes)"
}

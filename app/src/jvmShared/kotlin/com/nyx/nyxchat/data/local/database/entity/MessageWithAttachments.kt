package com.nyx.nyxchat.data.local.database.entity

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Relation

/**
 * A message row with the display columns of its attachment items, for the message list.
 *
 * Room fills [attachments] from the `attachments` table in the same transaction as the message
 * query, and a `Flow` of these emits again whenever either table changes. The order of
 * [attachments] is not defined; the mapper sorts by item index.
 */
data class MessageWithAttachments(
    @Embedded
    val message: MessageEntity,

    @Relation(
        entity = AttachmentEntity::class,
        parentColumn = "id",
        entityColumn = "message_id",
    )
    val attachments: List<AttachmentSummary>,
)

/**
 * The columns of an `attachments` row that a message bubble needs, and the waveform of a voice
 * note from its `attachment_previews` row.
 *
 * A message list loads these instead of [AttachmentEntity], so the blob key, the digest, the blob
 * id, the upload session and the file names stay out of every list query. Of the preview only the
 * waveform comes along: it is at most 100 bytes and the voice bubble draws it at rest, while a
 * thumbnail is up to 2 048 bytes and stays behind, decoded on demand.
 */
data class AttachmentSummary(
    @ColumnInfo(name = "id")
    val id: String,

    @ColumnInfo(name = "message_id")
    val messageId: String,

    @ColumnInfo(name = "item_index")
    val itemIndex: Int,

    @ColumnInfo(name = "kind")
    val kind: String,

    @ColumnInfo(name = "media_type")
    val mediaType: String,

    @ColumnInfo(name = "sniffed_type")
    val sniffedType: String?,

    @ColumnInfo(name = "filename")
    val filename: String?,

    @ColumnInfo(name = "size")
    val size: Long,

    @ColumnInfo(name = "width")
    val width: Int?,

    @ColumnInfo(name = "height")
    val height: Int?,

    @ColumnInfo(name = "duration_ms")
    val durationMs: Long?,

    @ColumnInfo(name = "transfer_state")
    val transferState: String,

    @ColumnInfo(name = "transferred_bytes")
    val transferredBytes: Long,

    @ColumnInfo(name = "peer_fetch_state")
    val peerFetchState: String?,

    /**
     * The waveform column of the item's `attachment_previews` row, or null when the item has no
     * preview row. One to one: the preview's primary key is the item id. Room reads only the
     * columns of [AttachmentWaveform], so the thumbnail stays behind.
     */
    @Relation(
        entity = AttachmentPreviewEntity::class,
        parentColumn = "id",
        entityColumn = "attachment_id",
    )
    val preview: AttachmentWaveform? = null,
)

/**
 * The one column of an `attachment_previews` row the message list loads: a voice note's
 * `waveform`, null for an image's or a video's preview, which holds a thumbnail only.
 *
 * [equals] compares the bytes by content, and [toString] leaves them out.
 */
data class AttachmentWaveform(
    @ColumnInfo(name = "waveform")
    val waveform: ByteArray?,
) {
    override fun equals(other: Any?): Boolean = this === other || other is AttachmentWaveform && waveform.contentEquals(other.waveform)

    override fun hashCode(): Int = waveform?.contentHashCode() ?: 0

    override fun toString(): String = "AttachmentWaveform(waveform=${waveform?.size})"
}

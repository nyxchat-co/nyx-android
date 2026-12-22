package com.nyx.nyxchat.data.local.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.PrimaryKey

/**
 * The thumbnail or waveform of one attachment item (`docs/protocols/attachments.md`, "On the device"), added in v7.
 *
 * A table of its own, so a message list never loads preview bytes and every query stays far from
 * the CursorWindow limit. Deleted with its item by the foreign key.
 *
 * [equals] compares the bytes by content, and [toString] leaves them out.
 */
@Entity(
    tableName = "attachment_previews",
    foreignKeys = [
        ForeignKey(
            entity = AttachmentEntity::class,
            parentColumns = ["id"],
            childColumns = ["attachment_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class AttachmentPreviewEntity(
    @PrimaryKey
    @ColumnInfo(name = "attachment_id")
    val attachmentId: String,

    /** A baseline JPEG of at most 2 048 bytes, images and video. */
    @ColumnInfo(name = "thumb")
    val thumb: ByteArray? = null,

    /** 1 to 100 amplitude bytes, voice. */
    @ColumnInfo(name = "waveform")
    val waveform: ByteArray? = null,
) {
    override fun equals(other: Any?): Boolean = this === other ||
        other is AttachmentPreviewEntity &&
        attachmentId == other.attachmentId &&
        thumb.contentEquals(other.thumb) &&
        waveform.contentEquals(other.waveform)

    override fun hashCode(): Int = attachmentId.hashCode()

    override fun toString(): String = "AttachmentPreviewEntity(attachmentId=$attachmentId, thumb=${thumb?.size}, waveform=${waveform?.size})"
}

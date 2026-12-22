package com.nyx.nyxchat.data.local.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.PrimaryKey

/**
 * The thumbnail of a message's link preview, as the raw JPEG (at most 32 768 bytes), added in v16.
 * Kept apart from `messages` so no message query reads the picture. It goes with its message by the
 * foreign key, and is written in the same transaction as the message.
 */
@Entity(
    tableName = "link_preview_thumbs",
    foreignKeys = [
        ForeignKey(
            entity = MessageEntity::class,
            parentColumns = ["id"],
            childColumns = ["message_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
class LinkPreviewThumbEntity(
    @PrimaryKey
    @ColumnInfo(name = "message_id")
    val messageId: String,

    @ColumnInfo(name = "thumb")
    val thumb: ByteArray,
)

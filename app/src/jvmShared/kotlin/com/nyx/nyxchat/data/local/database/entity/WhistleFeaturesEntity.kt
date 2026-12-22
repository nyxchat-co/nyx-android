package com.nyx.nyxchat.data.local.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.PrimaryKey

/**
 * What a whistle thread's organisation takes from the source (`docs/protocols/attachments.md`), one row per whistle conversation, deleted with it by the foreign key.
 *
 * The accept that bound the thread DID writes it.
 *
 * [receive] holds `AttachmentKind` names, comma-separated, in the kinds' order; a name a later
 * build does not know is skipped when it is read.
 */
@Entity(
    tableName = "whistle_features",
    foreignKeys = [
        ForeignKey(
            entity = ConversationEntity::class,
            parentColumns = ["id"],
            childColumns = ["conversation_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class WhistleFeaturesEntity(
    @PrimaryKey
    @ColumnInfo(name = "conversation_id")
    val conversationId: String,

    /** Whether the organisation lists `attachments/1`. */
    @ColumnInfo(name = "supports_attachments")
    val supportsAttachments: Boolean,

    /** The kinds the organisation receives; empty when it lists no `attachments/1`. */
    @ColumnInfo(name = "receive")
    val receive: String,

    /** The largest `padded_size` the organisation receives; 0 when it lists no `attachments/1`. */
    @ColumnInfo(name = "max_bytes")
    val maxBytes: Long,
)

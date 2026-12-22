package com.nyx.nyxchat.data.local.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.PrimaryKey

/**
 * Our own profile picture as the raw JPEG (at most 32 768 bytes). One row, `id` always 0, kept
 * apart from `account` so no account read carries the bytes.
 */
@Entity(tableName = "account_avatar")
class AccountAvatarEntity(
    @PrimaryKey
    val id: Int = ROW_ID,

    @ColumnInfo(name = "jpeg")
    val jpeg: ByteArray,
) {
    override fun toString(): String = "AccountAvatarEntity()"

    companion object {
        const val ROW_ID = 0
    }
}

/**
 * The picture a contact or a group's creator set, as the raw JPEG (at most 32 768 bytes). Kept
 * apart from `conversations` so no list query reads it, and gone with its conversation.
 */
@Entity(
    tableName = "conversation_avatars",
    foreignKeys = [
        ForeignKey(
            entity = ConversationEntity::class,
            parentColumns = ["id"],
            childColumns = ["conversation_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
class ConversationAvatarEntity(
    @PrimaryKey
    @ColumnInfo(name = "conversation_id")
    val conversationId: String,

    @ColumnInfo(name = "jpeg")
    val jpeg: ByteArray,
) {
    override fun toString(): String = "ConversationAvatarEntity()"
}

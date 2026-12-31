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

/**
 * The picture the user gave a contact, as the raw JPEG (at most 32 768 bytes), keyed by the chat and gone with it. It is the user's
 * word for a person: the fetcher, its repository and the archive read it, and nothing that writes a frame does, so the contact is
 * never sent it nor told of it. [rev] is only the image's cache identity.
 */
@Entity(
    tableName = "contact_pictures",
    foreignKeys = [
        ForeignKey(
            entity = ConversationEntity::class,
            parentColumns = ["id"],
            childColumns = ["conversation_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
class ContactPictureEntity(
    @PrimaryKey
    @ColumnInfo(name = "conversation_id")
    val conversationId: String,

    @ColumnInfo(name = "jpeg")
    val jpeg: ByteArray,

    @ColumnInfo(name = "rev")
    val rev: Long,
) {
    override fun toString(): String = "ContactPictureEntity()"
}

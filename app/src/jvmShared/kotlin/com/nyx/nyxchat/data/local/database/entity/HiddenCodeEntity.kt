package com.nyx.nyxchat.data.local.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * The secret code that reveals the hidden chats, as a salted tag: one row, `id` always 0.
 *
 * [tag] is `HMAC-SHA256(HKDF(data keys, "nyx-hidden-code-v1"), salt || code)`, made inside the key
 * vault, so the code is not in the database and the tag cannot be tested without the data keys.
 * The row is device-local and is never exported.
 */
@Entity(tableName = "hidden_code")
data class HiddenCodeEntity(
    @PrimaryKey
    val id: Int = ROW_ID,

    @ColumnInfo(name = "salt", typeAffinity = ColumnInfo.BLOB)
    val salt: ByteArray,

    @ColumnInfo(name = "tag", typeAffinity = ColumnInfo.BLOB)
    val tag: ByteArray,
) {
    // The tag is the check value of the code
    override fun toString(): String = "HiddenCodeEntity()"

    override fun equals(other: Any?): Boolean = other is HiddenCodeEntity && id == other.id && salt.contentEquals(other.salt) && tag.contentEquals(other.tag)

    override fun hashCode(): Int = 31 * (31 * id + salt.contentHashCode()) + tag.contentHashCode()

    companion object {
        const val ROW_ID = 0
    }
}

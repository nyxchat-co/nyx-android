package com.nyx.nyxchat.data.local.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.nyx.nyxchat.data.local.database.entity.ContactPictureEntity

/**
 * The pictures the user gave contacts. Apart from [AvatarDao], which the control outbox holds: what writes a frame has no way to
 * these bytes.
 */
@Dao
interface ContactPictureDao {

    @Query("SELECT jpeg FROM contact_pictures WHERE conversation_id = :conversationId")
    suspend fun of(conversationId: String): ByteArray?

    @Query("SELECT rev FROM contact_pictures WHERE conversation_id = :conversationId")
    suspend fun revOf(conversationId: String): Long?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(picture: ContactPictureEntity)

    @Query("DELETE FROM contact_pictures WHERE conversation_id = :conversationId")
    suspend fun delete(conversationId: String)
}

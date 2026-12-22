package com.nyx.nyxchat.data.local.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.nyx.nyxchat.data.local.database.entity.AccountAvatarEntity
import com.nyx.nyxchat.data.local.database.entity.ConversationAvatarEntity
import kotlinx.coroutines.flow.Flow

/** The picture bytes: ours and the one each chat holds. The revisions live on `account` and `conversations`. */
@Dao
interface AvatarDao {

    @Query("SELECT jpeg FROM account_avatar WHERE id = 0")
    suspend fun own(): ByteArray?

    @Query("SELECT EXISTS(SELECT 1 FROM account_avatar WHERE id = 0)")
    fun observeHasOwn(): Flow<Boolean>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putOwn(avatar: AccountAvatarEntity)

    @Query("DELETE FROM account_avatar")
    suspend fun deleteOwn()

    @Query("SELECT jpeg FROM conversation_avatars WHERE conversation_id = :conversationId")
    suspend fun of(conversationId: String): ByteArray?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(avatar: ConversationAvatarEntity)

    @Query("DELETE FROM conversation_avatars WHERE conversation_id = :conversationId")
    suspend fun delete(conversationId: String)
}

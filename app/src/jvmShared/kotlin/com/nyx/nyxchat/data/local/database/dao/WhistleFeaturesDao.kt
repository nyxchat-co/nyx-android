package com.nyx.nyxchat.data.local.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.nyx.nyxchat.data.local.database.entity.WhistleFeaturesEntity
import kotlinx.coroutines.flow.Flow

/**
 * Data Access Object for `whistle_features` (`docs/protocols/attachments.md`): what each whistle thread's
 * organisation takes from the source, one row per thread.
 */
@Dao
interface WhistleFeaturesDao {

    /** [conversationId]'s row, now and on every change; null while it has none. */
    @Query("SELECT * FROM whistle_features WHERE conversation_id = :conversationId")
    fun observe(conversationId: String): Flow<WhistleFeaturesEntity?>

    /** [conversationId]'s row, or null when it has none. */
    @Query("SELECT * FROM whistle_features WHERE conversation_id = :conversationId")
    suspend fun get(conversationId: String): WhistleFeaturesEntity?

    /** Writes [row] in place of what its thread held. Its conversation must exist. */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(row: WhistleFeaturesEntity)
}

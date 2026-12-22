package com.nyx.nyxchat.data.local.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.nyx.nyxchat.data.local.database.entity.CallEntity
import com.nyx.nyxchat.data.local.database.entity.CallSeenEntity
import kotlinx.coroutines.flow.Flow

/** The visible call log and the `call_seen` dedupe set. */
@Dao
interface CallDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(call: CallEntity)

    @Query("SELECT * FROM calls WHERE call_id = :callId")
    suspend fun get(callId: String): CallEntity?

    /** The call log tab: calls of a hidden conversation are not listed (they show in that chat once it is open). */
    @Query(
        """
        SELECT calls.* FROM calls
        INNER JOIN conversations ON conversations.id = calls.conversation_id
        WHERE conversations.is_hidden = 0
        ORDER BY calls.created_at DESC
        """,
    )
    fun observeAll(): Flow<List<CallEntity>>

    @Query("SELECT * FROM calls WHERE conversation_id = :conversationId ORDER BY created_at DESC")
    fun observeFor(conversationId: String): Flow<List<CallEntity>>

    @Query("DELETE FROM calls WHERE call_id = :callId")
    suspend fun delete(callId: String)

    @Query("DELETE FROM calls WHERE call_id IN (:callIds)")
    suspend fun deleteAll(callIds: List<String>)

    @Query("DELETE FROM calls WHERE conversation_id = :conversationId")
    suspend fun deleteForConversation(conversationId: String)

    /** Clears the call log tab: the calls of a hidden conversation stay, as the tab never lists them. */
    @Query("DELETE FROM calls WHERE conversation_id NOT IN (SELECT id FROM conversations WHERE is_hidden = 1)")
    suspend fun clearVisible()

    @Query("SELECT * FROM calls WHERE outcome = 'IN_PROGRESS'")
    suspend fun inProgress(): List<CallEntity>

    /** A call still in progress when the process died can never end by itself: one that never connected failed, one that did connected and stays answered. */
    @Query("UPDATE calls SET outcome = CASE WHEN connected_at IS NULL THEN 'FAILED' ELSE 'ANSWERED' END, ended_at = :now WHERE outcome = 'IN_PROGRESS'")
    suspend fun failInterrupted(now: Long)

    @Query("DELETE FROM calls WHERE created_at < :before")
    suspend fun pruneBefore(before: Long)

    @Query("SELECT * FROM call_seen WHERE call_hash = :hash")
    suspend fun seen(hash: String): CallSeenEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putSeen(row: CallSeenEntity)

    @Query("DELETE FROM call_seen WHERE expires_at < :now")
    suspend fun pruneSeen(now: Long)
}

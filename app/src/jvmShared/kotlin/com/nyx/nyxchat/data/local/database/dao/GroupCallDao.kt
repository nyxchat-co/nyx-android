package com.nyx.nyxchat.data.local.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.nyx.nyxchat.data.local.database.entity.GroupCallEntity
import com.nyx.nyxchat.domain.gcall.GroupCallRules
import kotlinx.coroutines.flow.Flow

/** The group calls of the group chats: their rows, the secrets of the live ones, and what the chat shows. */
@Dao
interface GroupCallDao {

    /** @return the row id, or -1 when the call id is already known and nothing was written. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(call: GroupCallEntity): Long

    @Query("SELECT * FROM group_calls WHERE call_id = :callId")
    suspend fun get(callId: String): GroupCallEntity?

    @Query(
        "SELECT EXISTS(SELECT 1 FROM group_calls WHERE group_id = :groupId AND call_id != :callId AND status = 'LIVE' " +
            "AND (received_at >= :since OR (own_start = 0 AND received_at >= :since - ${GroupCallRules.RING_SPREAD_MAX_MS})))",
    )
    suspend fun hasLaterLive(groupId: String, callId: String, since: Long): Boolean

    @Query("SELECT * FROM group_calls WHERE group_id = :groupId ORDER BY started_at ASC")
    fun observeFor(groupId: String): Flow<List<GroupCallEntity>>

    /** Ends the call and blanks its secret, keeping the first end time. */
    @Query("UPDATE group_calls SET status = 'ENDED', secret = NULL, ended_at = COALESCE(ended_at, :at) WHERE call_id = :callId")
    suspend fun end(callId: String, at: Long)

    @Query("UPDATE group_calls SET joined_at = :at WHERE call_id = :callId")
    suspend fun markJoined(callId: String, at: Long)

    /** A call whose room has expired ends here, and nothing is left of its secret. */
    @Query("UPDATE group_calls SET status = 'ENDED', secret = NULL, ended_at = COALESCE(ended_at, :now) WHERE status = 'LIVE' AND received_at < :before")
    suspend fun expire(before: Long, now: Long)

    /** Forgets the calls that ended before [before]. */
    @Query("DELETE FROM group_calls WHERE status = 'ENDED' AND ended_at < :before")
    suspend fun pruneEndedBefore(before: Long)
}

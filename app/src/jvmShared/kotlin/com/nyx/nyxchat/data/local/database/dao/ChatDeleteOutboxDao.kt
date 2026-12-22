package com.nyx.nyxchat.data.local.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.nyx.nyxchat.data.local.database.entity.ChatDeleteOutboxEntity

/** Data Access Object for the `chat-delete` requests still owed to the peers of deleted chats. */
@Dao
interface ChatDeleteOutboxDao {

    /** IGNORE: a request already queued for the pair keeps its first [ChatDeleteOutboxEntity.queuedAt]. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun enqueue(row: ChatDeleteOutboxEntity)

    /** Every request still owed, oldest first. */
    @Query("SELECT * FROM chat_delete_outbox ORDER BY queued_at ASC")
    suspend fun getAll(): List<ChatDeleteOutboxEntity>

    /** Whether a request is still owed from [ourDid]: its mailbox must stay open until the frame has left. */
    @Query("SELECT COUNT(*) > 0 FROM chat_delete_outbox WHERE our_did = :ourDid")
    suspend fun hasQueuedFrom(ourDid: String): Boolean

    /** Ends the request for the pair; returns the number of rows removed (0 or 1). */
    @Query("DELETE FROM chat_delete_outbox WHERE our_did = :ourDid AND peer_did = :peerDid")
    suspend fun remove(ourDid: String, peerDid: String): Int
}

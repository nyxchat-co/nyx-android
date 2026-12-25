package com.nyx.nyxchat.data.local.database.dao

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.nyx.nyxchat.data.local.database.entity.MailboxEntity
import kotlinx.coroutines.flow.Flow

/** Data Access Object for `mailboxes` (`docs/protocols/mailboxes.md`): one row per mailbox DID. */
@Dao
interface MailboxDao {

    @Query("SELECT * FROM mailboxes WHERE did = :did")
    suspend fun get(did: String): MailboxEntity?

    @Query("SELECT did FROM mailboxes")
    suspend fun allDids(): List<String>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(row: MailboxEntity)

    @Query("SELECT * FROM mailboxes")
    suspend fun all(): List<MailboxEntity>

    /** Each mailbox with the mute of the chat it belongs to, as it changes: what the closed app's wake store is kept equal to. */
    @Query(
        "SELECT m.wake_key AS wakeKey, m.state AS state, m.conversation AS conversation, c.muted_until AS mutedUntil, COALESCE(c.blocked, 0) AS blocked " +
            "FROM mailboxes m LEFT JOIN conversations c ON c.id = m.conversation",
    )
    fun observeWake(): Flow<List<MailboxWakeRow>>

    @Query("SELECT * FROM mailboxes WHERE replaces IS NOT NULL OR moves_to IS NOT NULL")
    suspend fun rebinding(): List<MailboxEntity>

    /** Starts the move back of [did] to [movesTo], with the stamps of any earlier move zeroed; 0 when the row is not an active mailbox with no move. */
    @Query(
        "UPDATE mailboxes SET moves_to = :movesTo, rebind_sent_at = 0, confirmed_at = 0, old_close_at = 0 " +
            "WHERE did = :did AND replaces IS NULL AND moves_to IS NULL AND state = 'ACTIVE'",
    )
    suspend fun startMoveBack(did: String, movesTo: String): Int

    @Query("UPDATE mailboxes SET rebind_sent_at = :sentAt WHERE did = :did AND moves_to IS NOT NULL")
    suspend fun markBackSent(did: String, sentAt: Long)

    /** Ends the move back of [did]; a row that is CLOSING keeps the due time of its close. */
    @Query("UPDATE mailboxes SET moves_to = NULL, rebind_sent_at = 0, confirmed_at = 0, old_close_at = CASE WHEN state = 'CLOSING' THEN old_close_at ELSE 0 END WHERE did = :did")
    suspend fun clearMoveBack(did: String)

    /** Hands the mailbox [did] of a confirmed move back to the closer in one step: CLOSING, due at [dueAt], and no move any more. */
    @Query("UPDATE mailboxes SET state = 'CLOSING', old_close_at = CASE WHEN state = 'CLOSING' AND old_close_at > 0 THEN old_close_at ELSE :dueAt END, moves_to = NULL, rebind_sent_at = 0, confirmed_at = 0 WHERE did = :did")
    suspend fun closeMovedBack(did: String, dueAt: Long)

    /** The DIDs that unconfirmed moves back are going to. */
    @Query("SELECT moves_to FROM mailboxes WHERE moves_to IS NOT NULL AND confirmed_at = 0")
    suspend fun movingBackDids(): List<String>

    /** The own DID of the chat whose unconfirmed move names [newDid]: the mailbox of a move back, or the DID a new mailbox replaces. */
    @Query("SELECT did FROM mailboxes WHERE moves_to = :newDid AND confirmed_at = 0 UNION SELECT replaces FROM mailboxes WHERE did = :newDid AND replaces IS NOT NULL AND confirmed_at = 0")
    suspend fun pendingOldOf(newDid: String): String?

    @Query("UPDATE mailboxes SET replaces = :replaces, rebind_sent_at = :sentAt WHERE did = :did")
    suspend fun markRebindSent(did: String, replaces: String, sentAt: Long)

    @Query("UPDATE mailboxes SET confirmed_at = :at, old_close_at = :closeAt WHERE did = :did")
    suspend fun markRebindConfirmed(did: String, at: Long, closeAt: Long)

    /** Marks [did] CLOSING, due at [dueAt]; a row that is CLOSING already keeps the due time it had. */
    @Query("UPDATE mailboxes SET state = 'CLOSING', old_close_at = CASE WHEN state = 'CLOSING' AND old_close_at > 0 THEN old_close_at ELSE :dueAt END WHERE did = :did")
    suspend fun markClosing(did: String, dueAt: Long)

    @Query("UPDATE mailboxes SET old_close_at = :at WHERE did = :did")
    suspend fun setCloseAt(did: String, at: Long)

    @Query("UPDATE mailboxes SET renew_epoch = :epoch, renew_not_before = :at WHERE did = :did")
    suspend fun setRenewal(did: String, epoch: String, at: Long)

    @Query("UPDATE mailboxes SET replaces = NULL WHERE did = :did")
    suspend fun clearRebind(did: String)

    /**
     * Notes that the contact of [conversation] did not follow its move. The note is a row of `sync_revs`, which holds what only this
     * device knows of a chat and which no backup carries.
     */
    @Query("INSERT OR REPLACE INTO sync_revs (scope, rev) VALUES ('$QUIET_MOVE' || :conversation, 1)")
    suspend fun markQuietMove(conversation: String)

    @Query("DELETE FROM sync_revs WHERE scope = '$QUIET_MOVE' || :conversation")
    suspend fun clearQuietMove(conversation: String)

    @Query("SELECT id FROM conversations WHERE '$QUIET_MOVE' || id IN (SELECT scope FROM sync_revs)")
    suspend fun quietMoves(): List<String>

    @Query("SELECT * FROM mailboxes WHERE wake_key = :wakeKey")
    suspend fun byWakeKey(wakeKey: String): MailboxEntity?

    @Query("SELECT * FROM mailboxes WHERE conversation = :conversation AND state != 'CLOSING' AND NOT (moves_to IS NOT NULL AND confirmed_at > 0)")
    suspend fun forConversation(conversation: String): List<MailboxEntity>

    @Query("UPDATE mailboxes SET conversation = :conversation WHERE did = :did")
    suspend fun bindConversation(did: String, conversation: String)

    @Query("UPDATE mailboxes SET state = :state WHERE did = :did")
    suspend fun setState(did: String, state: String)

    @Query("DELETE FROM mailboxes WHERE did = :did")
    suspend fun delete(did: String)

    @Query("UPDATE mailboxes SET established = :established WHERE did = :did")
    suspend fun setEstablished(did: String, established: Boolean)

    @Query("UPDATE mailboxes SET last_traffic_at = :at WHERE did = :did")
    suspend fun markTraffic(did: String, at: Long)

    @Query("UPDATE mailboxes SET established = 1, last_auth_at = :at WHERE did = :did")
    suspend fun markAuthenticated(did: String, at: Long)

    companion object {
        const val QUIET_MOVE = "quiet-move:"
    }
}

/** One mailbox as the wake store sees it: its key, where it stands, the chat it carries and that chat's mute ([mutedUntil] null when not muted) and block. */
data class MailboxWakeRow(
    @ColumnInfo(name = "wakeKey") val wakeKey: String,
    @ColumnInfo(name = "state") val state: String,
    @ColumnInfo(name = "conversation") val conversation: String?,
    @ColumnInfo(name = "mutedUntil") val mutedUntil: Long?,
    @ColumnInfo(name = "blocked") val blocked: Boolean = false,
) {
    /** What the wake store mutes the key until: a blocked contact is muted for good, as on the main path. */
    val muteUntilMs: Long get() = if (blocked) Long.MAX_VALUE else mutedUntil ?: 0L
}

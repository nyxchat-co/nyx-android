package com.nyx.nyxchat.data.local.database.dao

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.nyx.nyxchat.data.local.database.entity.MailboxEntity
import com.nyx.nyxchat.data.local.database.entity.RemovalTelling
import kotlinx.coroutines.flow.Flow

/** A download of a mailbox chat that was started and has not finished, as [MailboxDao.startedDownloads] lists it. */
data class StartedDownload(val did: String, val conversationType: String, val kind: String, val paddedSize: Long, val itemId: String)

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
    @Transaction
    suspend fun startMoveBack(did: String, movesTo: String): Int {
        // What was there before the mailbox stays left to expire once the move's stamp, which says so, is gone
        val confirmed = confirmedAtOf(did) ?: 0L
        if (confirmed > 0L) leaveBlobsToExpire(did, confirmed)
        return setMovingBack(did, movesTo)
    }

    @Query("SELECT confirmed_at FROM mailboxes WHERE did = :did")
    suspend fun confirmedAtOf(did: String): Long?

    @Query(
        "UPDATE mailboxes SET moves_to = :movesTo, rebind_sent_at = 0, confirmed_at = 0, old_close_at = 0 " +
            "WHERE did = :did AND replaces IS NULL AND moves_to IS NULL AND state = 'ACTIVE'",
    )
    suspend fun setMovingBack(did: String, movesTo: String): Int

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

    /**
     * The move of [did], either way, was confirmed at [at]. The blobs the chat's former account uploaded are never named on the
     * new one's link: they expire, and an upload it began is begun again.
     */
    @Transaction
    suspend fun markRebindConfirmed(did: String, at: Long, closeAt: Long) {
        setRebindConfirmed(did, at, closeAt)
        forgetUnfinishedUploads(did)
        leaveBlobsToExpire(did, at)
    }

    @Query("UPDATE mailboxes SET confirmed_at = :at, old_close_at = :closeAt WHERE did = :did")
    suspend fun setRebindConfirmed(did: String, at: Long, closeAt: Long)

    @Query(
        "UPDATE attachments SET blob_id = NULL, upload_url = NULL, transferred_bytes = 0, " +
            "transfer_state = CASE WHEN transfer_state = 'UPLOADING' THEN 'ENCRYPTED' ELSE transfer_state END " +
            "WHERE uploaded_at IS NULL AND upload_url IS NOT NULL AND conversation_id = (SELECT conversation FROM mailboxes WHERE did = :did) " +
            "AND message_id IN (SELECT id FROM messages WHERE wire_id = id)",
    )
    suspend fun forgetUnfinishedUploads(did: String)

    /** Marks the blobs of the chat of [did] from before [before] as left to expire: no delete of them is asked. */
    @Query(
        "UPDATE attachments SET peer_delete_state = 'DONE' WHERE blob_id IS NOT NULL AND message_timestamp <= :before " +
            "AND conversation_id = (SELECT conversation FROM mailboxes WHERE did = :did)",
    )
    suspend fun leaveBlobsToExpire(did: String, before: Long)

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

    /**
     * The mailboxes that hold something the person did, or a message of theirs not sent: a deleted chat, a leave, a removal,
     * an invite or its answer, a control frame of their chat that goes alone, a list the person said goes at once. Such a row counts when it is newer than the last
     * authentication, and again once it has stayed queued for [OWED_AGE_MS]: what was refused or left unanswered on a link
     * that did come up is not left until the mailbox's ordinary period. One dated after [now] does not count, since a clock set
     * back would keep it new for good. A leave is dated by when it may go. A link pair never owes for its items of no chat:
     * a report of a mailbox just made waits there, and a dial for it would tie that mailbox to the account.
     */
    @Query(
        "SELECT m.did FROM mailboxes m WHERE " +
            "EXISTS (SELECT 1 FROM chat_delete_outbox o WHERE o.our_did = m.did AND " +
            "(o.queued_at > m.last_auth_at OR o.queued_at <= :now - $OWED_AGE_MS) AND o.queued_at <= :now) " +
            "OR EXISTS (SELECT 1 FROM group_leave_outbox o WHERE o.our_group_did = m.did AND " +
            "(MAX(o.queued_at, o.not_before) > m.last_auth_at OR MAX(o.queued_at, o.not_before) <= :now - $OWED_AGE_MS) AND MAX(o.queued_at, o.not_before) <= :now) " +
            "OR EXISTS (SELECT 1 FROM group_remove_outbox o WHERE o.our_group_did = m.did AND " +
            "(o.queued_at > m.last_auth_at OR o.queued_at <= :now - $OWED_AGE_MS) AND o.queued_at <= :now) " +
            "OR EXISTS (SELECT 1 FROM group_invite_answer_outbox o WHERE o.our_group_did = m.did AND " +
            "(o.queued_at > m.last_auth_at OR o.queued_at <= :now - $OWED_AGE_MS) AND o.queued_at <= :now) " +
            "OR EXISTS (SELECT 1 FROM group_roster_outbox o WHERE o.group_id = m.conversation AND " +
            "(o.queued_at > m.last_auth_at OR o.queued_at <= :now - $OWED_AGE_MS) AND o.queued_at <= :now) " +
            "OR EXISTS (SELECT 1 FROM message_control_outbox o WHERE o.conversation_id = m.conversation AND (o.kind IN ($KINDS_SENT_ALONE) OR (o.removal = ${RemovalTelling.AT_ONCE} AND " +
            // What is queued for a contact's own computer may wait for good for a session, and the contact knows already
            "NOT EXISTS (SELECT 1 FROM devices d WHERE d.device_did = o.recipient_did AND d.root_did <> d.device_did))) AND " +
            "(o.queued_at > m.last_auth_at OR o.queued_at <= :now - $OWED_AGE_MS) AND o.queued_at <= :now) " +
            "OR EXISTS (SELECT 1 FROM messages x WHERE x.conversation_id = m.conversation AND x.wire_id = x.id AND x.status IN ('SENDING', 'FAILED') AND x.deleted_at IS NULL AND " +
            "(x.timestamp > m.last_auth_at OR x.timestamp <= :now - $OWED_AGE_MS) AND x.timestamp <= :now) " +
            // Only what was written here keeps a mailbox to leave from. The queue is read once for all mailboxes, not once for each
            "OR m.did IN (SELECT w.did FROM sync_outbox s CROSS JOIN mailboxes w ON w.did = json_extract(s.item, '$.via[0]') " +
            "WHERE s.queued_at <= :now AND json_extract(s.item, '$.t') = 'sent' AND " +
            "(s.queued_at > w.last_auth_at OR s.queued_at <= :now - $OWED_AGE_MS)) " +
            // An invite waiting for its turn goes from our DID in the invitee's chat, whose participants Gson writes with an escaped '='
            "OR EXISTS (SELECT 1 FROM group_invites i JOIN conversations c ON c.id = m.conversation AND c.type = 'DIRECT' " +
            "WHERE i.status = 'QUEUED' AND instr(replace(c.participants, '\\u003d', '='), '\"' || i.invitee_pairwise_did || '\"') > 0 AND " +
            "(i.created_at > m.last_auth_at OR i.created_at <= :now - $OWED_AGE_MS) AND i.created_at <= :now)",
    )
    suspend fun owing(now: Long): List<String>

    /**
     * The downloads that were started and have not finished, in the chats whose mailbox has not authenticated for
     * [OWED_AGE_MS]: they start at that authentication and at nothing else. Listed one by one, since whether one is held for
     * an unmetered network is not in its row.
     */
    @Query(
        "SELECT m.did AS did, c.type AS conversationType, a.kind AS kind, a.padded_size AS paddedSize, a.id AS itemId FROM mailboxes m " +
            "JOIN conversations c ON c.id = m.conversation JOIN attachments a ON a.conversation_id = m.conversation " +
            "WHERE a.transfer_state = 'DOWNLOADING' AND m.last_auth_at <= :now - $OWED_AGE_MS",
    )
    suspend fun startedDownloads(now: Long): List<StartedDownload>

    /** Whether a queued row for another device of ours leaves from [did] and from no other mailbox, its chat being gone. */
    @Query("SELECT COUNT(*) > 0 FROM sync_outbox WHERE json_extract(item, '$.t') = 'sent' AND json_extract(item, '$.via[0]') = :did")
    suspend fun owesSync(did: String): Boolean

    /** The linked devices of the contact of [conversation] still have to hear of its move. A row of `sync_revs`, as [markQuietMove] is. */
    @Query("INSERT OR REPLACE INTO sync_revs (scope, rev) VALUES ('$OWED_TELL' || :conversation, 1)")
    suspend fun markOwedTell(conversation: String)

    @Query("DELETE FROM sync_revs WHERE scope = '$OWED_TELL' || :conversation")
    suspend fun clearOwedTell(conversation: String)

    @Query("SELECT COUNT(*) > 0 FROM sync_revs WHERE scope = '$OWED_TELL' || :conversation")
    suspend fun owesTell(conversation: String): Boolean

    companion object {
        const val OWED_TELL = "tell-devices:"

        /** How long a queued row may stay before it counts for a dial whatever the last authentication was. */
        const val OWED_AGE_MS = 5 * 60_000L

        /** The kinds of the control outbox that are the person's own act and ride on no other frame. */
        private const val KINDS_SENT_ALONE = "'DELETE', 'EDIT', 'REACTION', 'PIN', 'TIMER', 'CONFIRM', 'MERGE'"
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

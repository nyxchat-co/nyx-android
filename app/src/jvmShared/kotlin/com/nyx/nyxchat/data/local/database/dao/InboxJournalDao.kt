package com.nyx.nyxchat.data.local.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.local.database.entity.InboxJournalEntity
import com.nyx.nyxchat.data.local.database.entity.InboxState

/**
 * What [InboxJournalDao.admit] found: the journal [row] of the frame, and whether this call wrote it.
 *
 * @property row the row as the call left it: a PENDING row is claimed for a run of the handlers
 *   (see [InboxJournalDao.claim]), so its attempts include this run; a row given up on in the call
 *   is DEAD
 * @property isNew true when the frame was not in the journal and this call inserted its PENDING row
 */
class InboxAdmission(val row: InboxJournalEntity, val isNew: Boolean) {
    override fun toString(): String = "InboxAdmission(isNew=$isNew, row=$row)"
}

/**
 * DAO of the inbound journal (`inbox_journal`, [InboxJournalEntity]).
 *
 * `InboundPipeline`'s dispatch stage is the only writer and is a single coroutine, so the
 * methods that touch one row need no more than the guards in their WHERE clauses: a state
 * change applies only to a PENDING row, so a late call can neither revive a DONE row nor undo a
 * DEAD one. The check-then-write of [admit], [claim] and [recordFailure] runs in a Room transaction.
 *
 * `attempts` counts the runs of the handlers started, not the runs that failed: a run is counted
 * when it is claimed, before any handler acts. A run that never returns (the process dies, a
 * native call hangs) therefore still spends its attempt, and a row cannot be replayed at every
 * session start without bound. A run that ends only because the session closed under it says
 * nothing about the frame, and gives its attempt back ([releaseAttempt]).
 */
@Dao
abstract class InboxJournalDao {

    /** IGNORE: a frame or a (sender, id) pair already journaled keeps its row. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insert(row: InboxJournalEntity): Long

    @Query("SELECT * FROM inbox_journal WHERE frame_digest = :digest")
    abstract suspend fun get(digest: String): InboxJournalEntity?

    @Query("SELECT * FROM inbox_journal WHERE sender_did = :senderDid AND message_id = :messageId")
    abstract suspend fun getByMessage(senderDid: String, messageId: String): InboxJournalEntity?

    /** Every PENDING row, in the order the frames were taken in. */
    @Query("SELECT * FROM inbox_journal WHERE state = 'PENDING' ORDER BY rowid ASC")
    abstract suspend fun pending(): List<InboxJournalEntity>

    /** DONE: the handlers ran to the end. Drops the payload. @return 1 when a PENDING row changed */
    @Query("UPDATE inbox_journal SET state = 'DONE', payload = NULL WHERE frame_digest = :digest AND state = 'PENDING'")
    abstract suspend fun markDone(digest: String): Int

    /** DEAD: given up on. Drops the payload. @return 1 when a PENDING row changed */
    @Query("UPDATE inbox_journal SET state = 'DEAD', payload = NULL WHERE frame_digest = :digest AND state = 'PENDING'")
    abstract suspend fun markDead(digest: String): Int

    @Query("UPDATE inbox_journal SET attempts = attempts + 1 WHERE frame_digest = :digest AND state = 'PENDING'")
    abstract suspend fun incrementAttempts(digest: String): Int

    /** Gives back the attempt of a run that said nothing about the frame. @return 1 when a PENDING row changed */
    @Query("UPDATE inbox_journal SET attempts = attempts - 1 WHERE frame_digest = :digest AND state = 'PENDING' AND attempts > 0")
    abstract suspend fun releaseAttempt(digest: String): Int

    /**
     * Deletes the DONE and DEAD rows taken in strictly before [cutoff]. A PENDING row is never
     * deleted: its frame has still to be handled.
     *
     * @return how many rows went
     */
    @Query("DELETE FROM inbox_journal WHERE state IN ('DONE', 'DEAD') AND received_at < :cutoff")
    abstract suspend fun pruneSettledBefore(cutoff: Long): Int

    @Query("SELECT COUNT(*) FROM inbox_journal")
    abstract suspend fun count(): Int

    /**
     * Takes a frame in for a run of the handlers: returns the row it already has, or writes
     * [candidate] as its PENDING row, in one transaction, and claims the run ([claim]). A frame
     * already there is found by its digest, or by its (sender, message id) when the same sender
     * packed the same message again; a DONE or DEAD row found keeps its state, and a PENDING one
     * is the frame's retry.
     */
    @Transaction
    open suspend fun admit(candidate: InboxJournalEntity): InboxAdmission {
        require(candidate.state == InboxState.PENDING.name) { "A frame is admitted as PENDING" }
        val existing = get(candidate.frameDigest) ?: getByMessage(candidate.senderDid, candidate.messageId)
        if (existing != null) return InboxAdmission(claim(existing.frameDigest) ?: existing, isNew = false)
        val first = candidate.copy(attempts = 1)
        insert(first)
        return InboxAdmission(first, isNew = true)
    }

    /**
     * Counts a run of the handlers on the row [digest], before any handler acts, in one
     * transaction. A PENDING row whose [AppConstants.WebSocket.INBOX_MAX_HANDLER_ATTEMPTS] runs
     * are all spent is marked DEAD instead and not run again.
     *
     * @return the row as it stands afterwards (DEAD when its budget was spent, DONE or DEAD as
     *   they were), or null when there is none
     */
    @Transaction
    open suspend fun claim(digest: String): InboxJournalEntity? {
        val row = get(digest) ?: return null
        if (row.state != InboxState.PENDING.name) return row
        if (row.attempts >= AppConstants.WebSocket.INBOX_MAX_HANDLER_ATTEMPTS) {
            markDead(digest)
        } else {
            incrementAttempts(digest)
        }
        return get(digest)
    }

    /**
     * Settles a run of the handlers that failed on the PENDING row [digest]: the run was counted
     * when it was claimed, so the row goes DEAD once [maxAttempts] runs have been spent.
     *
     * @return the row as it stands afterwards, or null when it is no longer PENDING
     */
    @Transaction
    open suspend fun recordFailure(digest: String, maxAttempts: Int): InboxJournalEntity? {
        val row = get(digest) ?: return null
        if (row.state != InboxState.PENDING.name) return null
        if (row.attempts < maxAttempts) return row
        markDead(digest)
        return get(digest)
    }
}

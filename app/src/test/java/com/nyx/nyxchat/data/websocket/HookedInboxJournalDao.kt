package com.nyx.nyxchat.data.websocket

import com.nyx.nyxchat.data.local.database.dao.InboxAdmission
import com.nyx.nyxchat.data.local.database.dao.InboxJournalDao
import com.nyx.nyxchat.data.local.database.entity.InboxJournalEntity

/**
 * An [InboxJournalDao] over a real one, with a hook in front of the admission and one behind the
 * DONE write: where a test stops the process at the points a kill would land.
 */
class HookedInboxJournalDao(private val real: InboxJournalDao) : InboxJournalDao() {
    /** Runs before every [admit]; throwing from it is a process killed before the journal commit. */
    var beforeAdmit: suspend () -> Unit = {}

    /** Runs after every [markDone]; ending the session's scope from it is a process killed after the row settled, before the ACK. */
    var afterMarkDone: suspend () -> Unit = {}

    override suspend fun insert(row: InboxJournalEntity): Long = real.insert(row)

    override suspend fun get(digest: String): InboxJournalEntity? = real.get(digest)

    override suspend fun getByMessage(senderDid: String, messageId: String): InboxJournalEntity? = real.getByMessage(senderDid, messageId)

    override suspend fun pending(): List<InboxJournalEntity> = real.pending()

    override suspend fun markDone(digest: String): Int {
        val changed = real.markDone(digest)
        afterMarkDone()
        return changed
    }

    override suspend fun markDead(digest: String): Int = real.markDead(digest)

    override suspend fun incrementAttempts(digest: String): Int = real.incrementAttempts(digest)

    override suspend fun releaseAttempt(digest: String): Int = real.releaseAttempt(digest)

    override suspend fun claim(digest: String): InboxJournalEntity? = real.claim(digest)

    override suspend fun pruneSettledBefore(cutoff: Long): Int = real.pruneSettledBefore(cutoff)

    override suspend fun count(): Int = real.count()

    override suspend fun admit(candidate: InboxJournalEntity): InboxAdmission {
        beforeAdmit()
        return real.admit(candidate)
    }

    override suspend fun recordFailure(digest: String, maxAttempts: Int): InboxJournalEntity? = real.recordFailure(digest, maxAttempts)
}

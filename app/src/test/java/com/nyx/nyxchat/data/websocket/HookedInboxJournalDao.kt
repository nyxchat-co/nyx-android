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

    /** Set, every call fails with it, as on a database that closed or was found damaged. */
    var refusal: Exception? = null

    private suspend fun <T> refusing(call: suspend () -> T): T = refusal?.let { throw it } ?: call()

    override suspend fun insert(row: InboxJournalEntity): Long = refusing { real.insert(row) }

    override suspend fun get(digest: String): InboxJournalEntity? = refusing { real.get(digest) }

    override suspend fun getByMessage(senderDid: String, messageId: String): InboxJournalEntity? = refusing { real.getByMessage(senderDid, messageId) }

    override suspend fun pending(): List<InboxJournalEntity> = refusing { real.pending() }

    override suspend fun markDone(digest: String): Int {
        val changed = refusing { real.markDone(digest) }
        afterMarkDone()
        return changed
    }

    override suspend fun markDead(digest: String): Int = refusing { real.markDead(digest) }

    override suspend fun incrementAttempts(digest: String): Int = refusing { real.incrementAttempts(digest) }

    override suspend fun releaseAttempt(digest: String): Int = refusing { real.releaseAttempt(digest) }

    override suspend fun claim(digest: String): InboxJournalEntity? = refusing { real.claim(digest) }

    override suspend fun pruneSettledBefore(cutoff: Long): Int = refusing { real.pruneSettledBefore(cutoff) }

    override suspend fun count(): Int = refusing { real.count() }

    override suspend fun admit(candidate: InboxJournalEntity): InboxAdmission {
        beforeAdmit()
        return refusing { real.admit(candidate) }
    }

    override suspend fun recordFailure(digest: String, maxAttempts: Int): InboxJournalEntity? = refusing { real.recordFailure(digest, maxAttempts) }
}

package com.nyx.nyxchat.data.devices

import com.nyx.nyxchat.data.local.database.dao.DeviceDao
import com.nyx.nyxchat.data.local.database.dao.NEW_MAILBOX_SCOPE
import com.nyx.nyxchat.data.local.database.dao.NEW_MAILBOX_SCOPE_END
import com.nyx.nyxchat.data.local.database.endOnLock
import com.nyx.nyxchat.data.local.database.entity.SyncRevEntity
import com.nyx.nyxchat.domain.devices.MailboxWaits
import com.nyx.nyxchat.domain.storage.StorageClock
import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random
import kotlin.random.asKotlinRandom

/**
 * A mailbox a linked device has just made writes nothing for 2 to 8 hours after the main device's list names it, so that what it writes
 * first is not tied to the frame that brought the list. After that it writes first on a link-up the sweep dialled, or the one the
 * opening of its chat dialled, never on one a wake caused or one dialled again after it closed. Until then nothing is sealed from it
 * ([holdsSealing]). The wait is kept under the DID, 0 until a list names it, then the time it ends.
 *
 * A mailbox the person asked for ([asked]) waits no hours: once a list names it, it is owed its link at once ([due]), and the wait ends
 * with the link-up like any other.
 */
@Singleton
class NewMailboxWait internal constructor(
    private val dao: dagger.Lazy<DeviceDao>,
    private val mode: MaxAnonymityMode,
    private val random: Random,
    private val clock: () -> Long,
) : MailboxWaits {

    @Inject
    constructor(dao: dagger.Lazy<DeviceDao>, mode: MaxAnonymityMode, clock: StorageClock) : this(dao, mode, SecureRandom().asKotlinRandom(), clock::nowMillis)

    override suspend fun made(did: String) = dao.get().putRev(SyncRevEntity(NEW_MAILBOX_SCOPE + did, NOT_LISTED))

    override suspend fun listed(did: String) {
        val until = when (dao.get().revOf(NEW_MAILBOX_SCOPE + did)) {
            NOT_LISTED -> clock() + MIN_MS + random.nextLong(SPREAD_MS)
            ASKED -> ASKED_LISTED
            else -> return
        }
        dao.get().putRev(SyncRevEntity(NEW_MAILBOX_SCOPE + did, until))
    }

    /** The person asked for the chat of [did]: its mailbox waits no hours. Nothing is noted for a DID that has no wait. */
    suspend fun asked(did: String) {
        val until = dao.get().revOf(NEW_MAILBOX_SCOPE + did) ?: return
        dao.get().putRev(SyncRevEntity(NEW_MAILBOX_SCOPE + did, if (until == NOT_LISTED || until == ASKED) ASKED else ASKED_LISTED))
    }

    /** The mailboxes asked for that a list names and that have written nothing yet, as they change. */
    fun due(): Flow<Set<String>> = dao.get().observeScopesAt(NEW_MAILBOX_SCOPE, NEW_MAILBOX_SCOPE_END, ASKED_LISTED).endOnLock()
        .map { scopes -> scopes.mapTo(HashSet()) { it.removePrefix(NEW_MAILBOX_SCOPE) } as Set<String> }
        .distinctUntilChanged()

    /**
     * Whether the link-up of [did] writes nothing; [asked] when the sweep or the opening of its chat dialled it. The first one that may
     * write ends the wait.
     */
    suspend fun holds(did: String, asked: Boolean): Boolean {
        val until = dao.get().revOf(NEW_MAILBOX_SCOPE + did) ?: return false
        if (!(mode.isLevelChosen && mode.isOn())) {
            endAll()
            return false
        }
        if (!asked || running(until, clock())) return true
        dao.get().dropRev(NEW_MAILBOX_SCOPE + did)
        return false
    }

    /** Whether nothing is sealed from [did] yet, a send of the person's and the first frame of a session included. */
    suspend fun holdsSealing(did: String): Boolean {
        dao.get().revOf(NEW_MAILBOX_SCOPE + did) ?: return false
        if (mode.isLevelChosen && mode.isOn()) return true
        endAll()
        return false
    }

    /** The mailboxes whose wait is over and that have written nothing yet: the sweep owes each a turn. */
    suspend fun over(): Set<String> {
        val now = clock()
        return dao.get().revsBetween(NEW_MAILBOX_SCOPE, NEW_MAILBOX_SCOPE_END).filterNot { running(it.rev, now) }.mapTo(HashSet()) { it.scope.removePrefix(NEW_MAILBOX_SCOPE) }
    }

    /** A lower level ends every wait. */
    suspend fun endAll() = dao.get().dropScopesBetween(NEW_MAILBOX_SCOPE, NEW_MAILBOX_SCOPE_END)

    internal companion object {
        const val NOT_LISTED = 0L

        /** Asked for, and no list names it yet. */
        const val ASKED = -1L

        /** Asked for and named: a time long past, so the wait is over. */
        const val ASKED_LISTED = 1L
        const val MIN_MS = 2L * 60 * 60 * 1000
        const val SPREAD_MS = 6L * 60 * 60 * 1000

        /** Whether a wait kept as [until] still runs at [now]. One further ahead than any draw was left by a clock set back, and is over. */
        fun running(until: Long, now: Long): Boolean = until == NOT_LISTED || until == ASKED || until - now in 1..MIN_MS + SPREAD_MS
    }
}

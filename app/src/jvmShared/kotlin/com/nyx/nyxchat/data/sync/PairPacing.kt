package com.nyx.nyxchat.data.sync

import com.nyx.nyxchat.data.local.database.dao.DeviceDao
import com.nyx.nyxchat.data.local.preferences.AutoDownloadPreferences
import com.nyx.nyxchat.data.wake.WakeSlot
import com.nyx.nyxchat.data.wake.WakeTagStore
import com.nyx.nyxchat.data.whistle.MailboxRegistry
import com.nyx.nyxchat.domain.storage.StorageClock
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random
import kotlin.random.asKotlinRandom

/**
 * How a linked device at Maximum keeps a mailbox it makes and its link pairs apart in time (`docs/protocols/mailboxes.md`, "Mailboxes of
 * a linked device"): a mailbox is not made soon after a pair authenticated, a pair is not dialled by the app itself soon after a mint, and
 * a report that stays overdue gets a dial of the sweep. Every wait ends: the app's own dials are held for a few sessions only, and a lower
 * level ends all of it.
 */
@Singleton
class PairPacing internal constructor(
    private val preferences: AutoDownloadPreferences,
    private val dao: dagger.Lazy<DeviceDao>,
    private val registry: dagger.Lazy<MailboxRegistry>,
    private val wake: dagger.Lazy<WakeTagStore>,
    private val outbox: dagger.Lazy<SyncOutbox>,
    private val random: Random,
    private val clock: () -> Long,
) {

    @Inject
    constructor(
        preferences: AutoDownloadPreferences,
        dao: dagger.Lazy<DeviceDao>,
        registry: dagger.Lazy<MailboxRegistry>,
        wake: dagger.Lazy<WakeTagStore>,
        outbox: dagger.Lazy<SyncOutbox>,
        clock: StorageClock,
    ) : this(preferences, dao, registry, wake, outbox, SecureRandom().asKotlinRandom(), clock::nowMillis)

    /** How long this session has been open, and how long of it a report has been overdue. */
    @Volatile private var openMs = 0L
    private var overdueMs = 0L

    /** How far into this session the sweep may first dial a pair for an overdue report. */
    @Volatile private var floorMs = REPORT_FLOOR_MS

    fun sessionStarted() {
        openMs = 0
        overdueMs = 0
        // Used up in an earlier session, which ended before the floor was reached: a person whose sessions are short gets there too
        floorMs = if (reportWaitOver()) SHORT_FLOOR_MIN_MS + random.nextLong(SHORT_FLOOR_SPREAD_MS) else REPORT_FLOOR_MS
        val held = read(KEY_HELD_SESSIONS) ?: return
        if (held >= HELD_SESSIONS) clear(KEY_HELD_SESSIONS) else write(KEY_HELD_SESSIONS, held + 1)
    }

    /** [stepMs] more of an open session, counted while a report is overdue. Each session counts for [SESSION_COUNTS_MS] at least. */
    suspend fun tick(stepMs: Long) {
        openMs += stepMs
        if (!outbox.get().reportDue()) {
            overdueMs = 0
            clear(KEY_REPORT_OVERDUE, KEY_REPORT_WAIT)
            return
        }
        if (read(KEY_REPORT_WAIT) == null) write(KEY_REPORT_WAIT, REPORT_WAIT_MIN_MS + random.nextLong(REPORT_WAIT_SPREAD_MS))
        val before = if (overdueMs == 0L) 0L else overdueMs.coerceAtLeast(SESSION_COUNTS_MS)
        overdueMs += stepMs
        write(KEY_REPORT_OVERDUE, (read(KEY_REPORT_OVERDUE) ?: 0L) + overdueMs.coerceAtLeast(SESSION_COUNTS_MS) - before)
    }

    private fun reportWaitOver(): Boolean = read(KEY_REPORT_WAIT)?.let { (read(KEY_REPORT_OVERDUE) ?: 0L) >= it } == true

    /** The DIDs this device speaks as on its link pairs. */
    suspend fun pairs(): Set<String> = dao.get().ownDevices().mapTo(HashSet()) { it.linkOurDid }

    /** Whether the app itself leaves the link pairs alone now: after a mint, and while a mint waits for them to be left alone. */
    fun holdsDial(): Boolean {
        if (read(KEY_HELD_SESSIONS) != null) return true
        val until = read(KEY_QUIET_UNTIL) ?: return false
        // Further ahead than any draw: the clock was set back
        return until - clock() in 1..QUIET_MIN_MS + QUIET_SPREAD_MS
    }

    /** Whether the sweep puts a pair first for an overdue report, its link having authenticated at [lastAuthAt]. */
    suspend fun owesReport(lastAuthAt: Long): Boolean {
        if (!outbox.get().reportDue()) return false
        return clock() - lastAuthAt >= PAIR_PERIOD_MS || reportWaitOver() && openMs >= floorMs
    }

    /** Whether a pair's mailbox authenticated in the last [withinMs], or a wake hit of one is about to have it dialled. */
    suspend fun pairBusy(withinMs: Long): Boolean {
        val pairs = pairs()
        val boxes = registry.get().all().filter { it.did in pairs }
        val now = clock()
        // A link that stayed up is counted by its last frame
        if (boxes.any { now - maxOf(it.lastAuthAt, it.lastTrafficAt) in 0 until withinMs }) return true
        // While the pairs are held their hits are not dialled, so nothing of them reaches the mediator
        if (holdsDial()) return false
        val pending = wake.get().read().pending
        return boxes.any { WakeSlot.id(it.wakeKey) in pending }
    }

    /** A mint is ready and a pair is busy: the app's own dials of the pairs stop, for [HELD_SESSIONS] sessions at most. */
    fun mintWaitsForPair() {
        if (read(KEY_HELD_SESSIONS) == null) write(KEY_HELD_SESSIONS, 1)
    }

    /** No mint waits any more. */
    fun releasePairs() = clear(KEY_HELD_SESSIONS)

    /** A mailbox is about to be made: from now the app leaves the pairs alone for 10 to 40 minutes, also where the process ends here. */
    fun beforeMint() {
        releasePairs()
        write(KEY_QUIET_UNTIL, clock() + QUIET_MIN_MS + random.nextLong(QUIET_SPREAD_MS))
    }

    /** The level is below Maximum: nothing waits. */
    fun lowered() = clear(KEY_HELD_SESSIONS, KEY_QUIET_UNTIL, KEY_REPORT_OVERDUE, KEY_REPORT_WAIT)

    private fun read(key: String): Long? = preferences.getString(key)?.toLongOrNull()

    private fun write(key: String, value: Long) = preferences.putString(key, value.toString())

    private fun clear(vararg keys: String) {
        for (key in keys) if (!preferences.getString(key).isNullOrEmpty()) preferences.putString(key, "")
    }

    internal companion object {
        const val KEY_HELD_SESSIONS = "pair_held_sessions"
        const val KEY_QUIET_UNTIL = "pair_quiet_until"
        const val KEY_REPORT_OVERDUE = "pair_report_overdue_ms"
        const val KEY_REPORT_WAIT = "pair_report_wait_ms"

        /** For how many sessions in a row a mint that waits keeps the app's own dials off the pairs. */
        const val HELD_SESSIONS = 3L
        const val QUIET_MIN_MS = 10L * 60 * 1000
        const val QUIET_SPREAD_MS = 30L * 60 * 1000

        /** How long a pair is left after its authentication before the sweep is due there again, as for any mailbox in use. */
        const val PAIR_PERIOD_MS = 24L * 60 * 60 * 1000

        /** The time open a report is overdue before it has a dial of its own: 1 to 4 hours. */
        const val REPORT_WAIT_MIN_MS = 60L * 60 * 1000
        const val REPORT_WAIT_SPREAD_MS = 3L * 60 * 60 * 1000
        const val SESSION_COUNTS_MS = 10L * 60 * 1000

        /** That dial is not made this early in a session, or after a session that was too short for it, this early. */
        const val REPORT_FLOOR_MS = 10L * 60 * 1000
        const val SHORT_FLOOR_MIN_MS = 2L * 60 * 1000
        const val SHORT_FLOOR_SPREAD_MS = 60L * 1000
    }
}

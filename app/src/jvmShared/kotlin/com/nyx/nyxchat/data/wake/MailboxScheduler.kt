package com.nyx.nyxchat.data.wake

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.domain.whistle.catchUpGap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.ceil
import kotlin.random.Random

/**
 * Which mailbox links are up while the app is open (`docs/protocols/mailboxes.md`, "Connection strategy").
 * The rule is never one live socket per contact, and never one socket for two mailboxes:
 * - at most [AppConstants.Mailbox.HOT_MAX] links at once; the chat on screen is pinned and is never
 *   the one that makes room, and a link with no frame for [AppConstants.Mailbox.MAILBOX_IDLE_CLOSE_MS] closes;
 * - a link dials for a tag hit, a send, a pin and the sweep;
 * - catch-up after a hit: the pinned chat at once, the others in random order, the first after 0 to
 *   3 s, then gaps that average 8 s within 2 to 30 s;
 * - the sweep, for frames that are never hinted and to keep the 90-day stamp alive: one mailbox at a
 *   time, the least recently connected first with a random pick among the oldest quarter, gaps of 30
 *   to 90 s. A mailbox with traffic in the last 14 days is due once a day, any other once a week.
 *
 * The sweep and the catch-up take no turn while Tor is down, and a dial that does not come up is given up: links kept
 * waiting would all dial in the second Tor returned.
 *
 * A mailbox that owes something the person did is due at once and swept first, one a gap like any other, taking turns with
 * those merely due. One tried for it is left alone for [OWED_RETRY_MS], unless its ordinary period passes before that.
 *
 * A new mailbox whose wait is over writes its first frame only on a link-up it was dialled for ([MailboxActivity.first]). The
 * sweep takes it at its turn also while its link is up, pinned or not, and dials it anew.
 *
 * Links are opened and closed through a [MailboxDialer]; time and chance are parameters, so a test
 * runs it on virtual time.
 */
class MailboxScheduler(
    private val dialer: MailboxDialer,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: Random = Random.Default,
) {
    private val lock = Mutex()
    private val lastFrameAt = LinkedHashMap<String, Long>()
    private var pinned: String? = null
    private var catchUpJob: Job? = null
    private var background: List<Job> = emptyList()

    /** The DIDs whose links are up, in the order they were last used. */
    fun hot(): List<String> = synchronized(lastFrameAt) { lastFrameAt.keys.toList() }

    /** Starts the idle check and the sweep. */
    fun start() {
        if (background.any { it.isActive }) return
        background = listOf(
            scope.launch {
                while (isActive) {
                    delay(IDLE_CHECK_MS)
                    closeIdle()
                }
            },
            scope.launch {
                while (isActive) {
                    delay(sweepGap())
                    sweepOnce()
                }
            },
        )
    }

    fun stop() {
        background.forEach { it.cancel() }
        background = emptyList()
        catchUpJob?.cancel()
    }

    /** The chat on screen is [did] (or none): its link comes up at once and is not the one that makes room. */
    suspend fun pin(did: String?) {
        lock.withLock { pinned = did }
        if (did != null) bringUp(did)
    }

    /** The chat of [did] left the screen: its link is an ordinary one again. */
    suspend fun unpin(did: String) {
        lock.withLock { if (pinned == did) pinned = null }
    }

    /** A send needs [did]'s link. */
    suspend fun send(did: String): Boolean = bringUp(did)

    /** The mailbox [did] is owed a dial of its own now, as the sweep would give it at its turn. */
    suspend fun serve(did: String) {
        dialer.awaitReady()
        // A link that is up returns early from bringUp
        lock.withLock { synchronized(lastFrameAt) { lastFrameAt.remove(did) } }
        bringUp(did, forSweep = true)
    }

    /** A frame crossed [did]'s link, either way. */
    fun touch(did: String) {
        synchronized(lastFrameAt) { if (did in lastFrameAt) lastFrameAt[did] = clock() }
    }

    /** The wake keys [keys] hit: their mailboxes are caught up, pinned first. */
    fun onHits(keys: Set<String>) {
        scope.launch {
            val dids = keys.mapNotNull { dialer.mailboxOf(it) }.toSet()
            if (dids.isNotEmpty()) catchUp(dids)
        }
    }

    /** Catches up [dids]: the pinned one at once, the rest in random order with the first gap short and the next ones random. */
    suspend fun catchUp(dids: Set<String>) {
        val job = scope.launch {
            dialer.awaitReady()
            val pinnedNow = lock.withLock { pinned }
            if (pinnedNow != null && pinnedNow in dids) bringUp(pinnedNow, forHit = true)
            var first = true
            for (did in dids.filter { it != pinnedNow }.shuffled(random)) {
                delay(if (first) random.nextLong(AppConstants.Mailbox.CATCH_UP_FIRST_MAX_MS + 1) else catchUpGap())
                first = false
                bringUp(did, forHit = true)
            }
        }
        catchUpJob = job
        job.join()
    }

    /** Closes every unpinned link that carried no frame for the idle time. */
    suspend fun closeIdle() {
        val now = clock()
        val idle = lock.withLock {
            synchronized(lastFrameAt) { lastFrameAt.filter { (did, at) -> did != pinned && now - at >= AppConstants.Mailbox.MAILBOX_IDLE_CLOSE_MS }.keys.toList() }
        }
        idle.forEach { close(it) }
    }

    /** When each owing mailbox was put first. */
    private val sweptOwing = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** Whether the sweep's last pick owed something: the next one then goes to a mailbox that is merely due, when there is one. */
    @Volatile private var owedLast = false

    /** Dials the next mailbox of the sweep, or none when none is due. Returns its DID. */
    suspend fun sweepOnce(): String? {
        if (!dialer.ready()) return null
        val now = clock()
        val boxes = dialer.mailboxes()
        // A clock set back ends the wait too
        sweptOwing.values.removeAll { now - it !in 0 until OWED_RETRY_MS }
        val next = nextSweep(boxes, hot().toSet(), now, random, sweptOwing.keys, ordinaryFirst = owedLast) ?: return null
        owedLast = boxes.any { it.did == next && it.owes && !sweptOwing.containsKey(next) }
        if (owedLast) sweptOwing[next] = now
        // A link that is up returns early from bringUp, and this mailbox needs a dial of its own
        if (boxes.any { it.did == next && it.first }) lock.withLock { synchronized(lastFrameAt) { lastFrameAt.remove(next) } }
        return next.takeIf { bringUp(it, forSweep = true) }
    }

    private suspend fun bringUp(did: String, forHit: Boolean = false, forSweep: Boolean = false): Boolean {
        lock.withLock {
            if (did in synchronized(lastFrameAt) { lastFrameAt.keys }) {
                if (dialer.isUp(did)) {
                    touch(did)
                    return true
                }
                // The link closed by itself since: it is dialled again, not counted as up
                synchronized(lastFrameAt) { lastFrameAt.remove(did) }
            }
            makeRoom()
        }
        val up = when {
            forHit -> dialer.dialForHit(did)
            forSweep -> dialer.dialForSweep(did)
            else -> dialer.dial(did)
        }
        if (!up) {
            dialer.giveUp(did)
            return false
        }
        synchronized(lastFrameAt) { lastFrameAt[did] = clock() }
        return true
    }

    /** With the lock held: closes the unpinned link that has been quiet longest while the set is full. */
    private fun makeRoom() {
        val victim = synchronized(lastFrameAt) {
            if (lastFrameAt.size < AppConstants.Mailbox.HOT_MAX) null else lastFrameAt.entries.filter { it.key != pinned }.minByOrNull { it.value }?.key
        } ?: return
        synchronized(lastFrameAt) { lastFrameAt.remove(victim) }
        dialer.hangUp(victim)
    }

    private suspend fun close(did: String) {
        val removed = synchronized(lastFrameAt) { lastFrameAt.remove(did) != null }
        if (removed) dialer.hangUp(did)
    }

    private fun catchUpGap(): Long = exponentialGap(random)

    private fun sweepGap(): Long = random.nextLong(AppConstants.Mailbox.SWEEP_GAP_MIN_MS, AppConstants.Mailbox.SWEEP_GAP_MAX_MS + 1)

    internal companion object {
        const val IDLE_CHECK_MS = 10_000L

        /** A gap of the catch-up ([catchUpGap]). */
        fun exponentialGap(random: Random): Long = catchUpGap(random)

        /**
         * The mailbox the sweep dials next: among those not in [hot], or [MailboxActivity.first], and due (traffic in the last 14 days:
         * not connected for a day; any other: for a week), the least recently connected first, picked at
         * random from the oldest quarter. Null when none is due.
         */
        fun nextSweep(mailboxes: List<MailboxActivity>, hot: Set<String>, now: Long, random: Random, tried: Set<String> = emptySet(), ordinaryFirst: Boolean = false): String? {
            val due = mailboxes.filter { box ->
                val active = now - box.lastTrafficAtMs <= AppConstants.Mailbox.SWEEP_ACTIVE_WINDOW_MS
                val period = if (active) AppConstants.Mailbox.SWEEP_ACTIVE_PERIOD_MS else AppConstants.Mailbox.SWEEP_IDLE_PERIOD_MS
                (box.first || box.did !in hot) && ((box.owes && box.did !in tried) || now - box.lastConnectedAtMs >= period)
            }.sortedBy { it.lastConnectedAtMs }
            if (due.isEmpty()) return null
            val (owing, ordinary) = due.partition { it.owes && it.did !in tried }
            if (owing.isNotEmpty() && !(ordinaryFirst && ordinary.isNotEmpty())) return owing.random(random).did
            val pool = ordinary.ifEmpty { due }
            val oldestQuarter = pool.take(ceil(pool.size / OLDEST_FRACTION).toInt().coerceAtLeast(1))
            return oldestQuarter.random(random).did
        }

        private const val OLDEST_FRACTION = 4.0
        const val OWED_RETRY_MS = 10L * 60 * 1000
    }
}

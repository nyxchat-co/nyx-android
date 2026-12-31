package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.local.preferences.AutoDownloadPreferences
import com.nyx.nyxchat.di.WebSocketScope
import com.nyx.nyxchat.domain.devices.DeviceMinter
import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.ln
import kotlin.random.Random

/**
 * Moves the existing chats to mailboxes one at a time while a session is open (`docs/protocols/mailboxes.md`):
 * the gaps between two moves are exponential with the mean [meanGapMs], so a long run of chats does not
 * move in lockstep, and the answers, the resends and the closings of the old DIDs are looked at every
 * [SETTLE_EVERY_MS]. Below the maximum level the chats move back to the main account on the shorter gaps of
 * [backGapMs], about an hour of open-app time for all of them. Each direction keeps its own due time, and a
 * change of level ends a wait that was drawn for the other direction.
 */
@Singleton
class DidRebindScheduler @Inject constructor(
    private val sender: DidRebindSender,
    private val preferences: AutoDownloadPreferences,
    private val minter: DeviceMinter,
    private val mode: MaxAnonymityMode,
    @WebSocketScope private val scope: CoroutineScope,
) {
    private var jobs: List<Job> = emptyList()
    private val random = Random.Default

    fun start() {
        if (jobs.any { it.isActive }) return
        jobs = listOf(
            scope.launch {
                while (isActive) {
                    delay(SETTLE_EVERY_MS)
                    guarded { sender.settle() }
                }
            },
            scope.launch { sender.arrivals().collect { guarded { sender.onArrival(it.ourDid, it.peerDid) } } },
            scope.launch { moveChats() },
            scope.launch { mintDeviceDids() },
        )
    }

    private suspend fun moveChats() {
        while (currentCoroutineContext().isActive) {
            val back = !mode.isOn()
            val waiting = guardedCount { sender.waiting() }
            if (waiting == 0) {
                delay(SETTLE_EVERY_MS)
                continue
            }
            val key = if (back) KEY_NEXT_MOVE_BACK else KEY_NEXT_MOVE
            val now = System.currentTimeMillis()
            // Kept across restarts, so closing the app does not start the gap over
            val longest = if (back) BACK_LONGEST_GAP_MS else LONGEST_GAP_MS
            val due = stored(key, now, longest) ?: (now + (if (back) backGapMs(waiting, random.nextDouble()) else gapMs(waiting, random.nextDouble())).coerceAtMost(longest)).also {
                preferences.putString(key, it.toString())
                preferences.putString(if (back) KEY_NEXT_MOVE else KEY_NEXT_MOVE_BACK, "")
            }
            while (currentCoroutineContext().isActive && System.currentTimeMillis() < due && !mode.isOn() == back) {
                delay((due - System.currentTimeMillis()).coerceIn(1L, SETTLE_EVERY_MS))
            }
            if (!mode.isOn() != back) continue
            guarded { sender.moveNext() }
            preferences.putString(key, "")
        }
    }

    /**
     * Makes the DIDs a linked device still has to make. At Maximum that is the mailbox of one new chat at a time, on the same exponential gaps
     * as the chat moves, and a wait drawn is kept only while a chat waits: one left over would make the next new chat's mailbox as soon as
     * the chat came. Below it the join left them only when it could not make them all, or the mediator refused more that day: they are
     * made at once, and a pass that got nowhere waits longer each time.
     */
    private suspend fun mintDeviceDids() {
        // What an earlier version kept its wait under
        if (!preferences.getString(KEY_EARLIER_MINT).isNullOrEmpty()) preferences.putString(KEY_EARLIER_MINT, "")
        var wait = SETTLE_EVERY_MS
        while (currentCoroutineContext().isActive) {
            val waiting = if (mode.isLevelChosen) guardedCount { minter.pending() } else 0
            if (waiting == 0 || !mode.isOn()) forgetMintWait()
            when {
                waiting == 0 -> delay(SETTLE_EVERY_MS)
                mode.isOn() -> mintOnSchedule(waiting)
                else -> {
                    wait = if (guardedCount { minter.mintAll() } > 0) SETTLE_EVERY_MS else (wait * 2).coerceAtMost(MAX_MINT_WAIT_MS)
                    delay(wait)
                }
            }
        }
    }

    private suspend fun mintOnSchedule(waiting: Int) {
        preferences.getString(KEY_MINT_OWED)?.toLongOrNull()?.let { return mintOwed(it) }
        val now = System.currentTimeMillis()
        val kept = stored(KEY_NEXT_MINT, now, LONGEST_GAP_MS)
        // Overdue: the session has just opened, and a mailbox made beside its first dials would be tied to them
        if (kept != null && kept <= now) {
            val owed = OVERDUE_MIN_MS + (OVERDUE_SPREAD_MS * random.nextDouble()).toLong()
            preferences.putString(KEY_NEXT_MINT, "")
            return mintOwed(owed)
        }
        val due = kept ?: (now + gapMs(waiting, random.nextDouble()).coerceIn(MIN_MINT_GAP_MS, LONGEST_GAP_MS)).also { preferences.putString(KEY_NEXT_MINT, it.toString()) }
        delay(due - now)
        mint()
    }

    /**
     * Counts [owed], the time the app still has to be open, down while this session is, and mints shortly after it is used up. A session
     * takes off at least [SESSION_TAKES_MS], so that short ones get there too.
     */
    private suspend fun mintOwed(owed: Long) {
        val atStart = owed.coerceIn(0L, OVERDUE_MIN_MS + OVERDUE_SPREAD_MS)
        fun left(open: Long) = (atStart - maxOf(open, SESSION_TAKES_MS)).coerceAtLeast(0L)
        var open = 0L
        preferences.putString(KEY_MINT_OWED, left(open).toString())
        while (left(open) > 0L) {
            val step = (atStart - open).coerceAtMost(SETTLE_EVERY_MS)
            delay(step)
            if (!mode.isOn()) return
            open += step
            preferences.putString(KEY_MINT_OWED, left(open).toString())
        }
        delay(AFTER_USED_MIN_MS + (AFTER_USED_SPREAD_MS * random.nextDouble()).toLong())
        mint()
    }

    private suspend fun mint() {
        guarded { minter.mintAll(1) }
        forgetMintWait()
    }

    private fun forgetMintWait() {
        for (key in listOf(KEY_NEXT_MINT, KEY_MINT_OWED)) {
            if (!preferences.getString(key).isNullOrEmpty()) preferences.putString(key, "")
        }
    }

    /** The due time kept under [key]; none when it lies further ahead than any gap is, which a clock set back leaves. */
    private fun stored(key: String, now: Long, longest: Long): Long? = preferences.getString(key)?.toLongOrNull()?.takeIf { it - now <= longest }

    private suspend fun guardedCount(count: suspend () -> Int): Int = try {
        count()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        0
    }

    fun stop() {
        jobs.forEach { it.cancel() }
        jobs = emptyList()
    }

    private suspend fun guarded(step: suspend () -> Unit) {
        try {
            step()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "A chat move step failed (${e.javaClass.simpleName})")
        }
    }

    internal companion object {
        const val TAG = "DidRebindScheduler"
        const val KEY_NEXT_MOVE = "rebind_next_move_at"
        const val KEY_NEXT_MOVE_BACK = "rebind_next_move_back_at"
        const val KEY_NEXT_MINT = "device_next_new_mint_at"
        const val KEY_EARLIER_MINT = "device_next_mint_at"

        /** The time the app still has to be open before a mint that was overdue is made. */
        const val KEY_MINT_OWED = "device_new_mint_owed_ms"

        /** No wait for a new chat's mailbox is drawn shorter than this. */
        const val MIN_MINT_GAP_MS = 30L * 60 * 1000

        /** The time the app has to be open before a mint that was overdue when a session opened: at least this, and up to the spread more. */
        const val OVERDUE_MIN_MS = 5L * 60 * 1000
        const val OVERDUE_SPREAD_MS = 35L * 60 * 1000

        /** The least a session takes off the time owed. */
        const val SESSION_TAKES_MS = 3L * 60 * 1000

        /** How long after the time owed is used up, or after the session opened with it used up, the mint follows. */
        const val AFTER_USED_MIN_MS = 30L * 1000
        const val AFTER_USED_SPREAD_MS = 90L * 1000
        const val SETTLE_EVERY_MS = 15_000L
        const val MAX_MINT_WAIT_MS = 60L * 60 * 1000
        const val SPREAD_MS = 7L * 24 * 60 * 60 * 1000
        const val MIN_MEAN_MS = 30L * 60 * 1000
        const val MAX_MEAN_MS = 6L * 60 * 60 * 1000
        const val BACK_SPREAD_MS = 60L * 60 * 1000
        const val BACK_MIN_MEAN_MS = 30L * 1000
        const val BACK_MAX_MEAN_MS = 5L * 60 * 1000

        /** No gap is drawn longer than these, four times the longest mean: what lies further ahead was not drawn by this clock. */
        const val LONGEST_GAP_MS = 4 * MAX_MEAN_MS
        const val BACK_LONGEST_GAP_MS = 4 * BACK_MAX_MEAN_MS

        /** The mean gap while [waiting] chats are left: the week divided between them, between 30 minutes and 6 hours. */
        fun meanGapMs(waiting: Int): Long = (SPREAD_MS / waiting.coerceAtLeast(1)).coerceIn(MIN_MEAN_MS, MAX_MEAN_MS)

        /** A gap drawn from the exponential distribution of that mean, from the uniform [uniform] in [0, 1). */
        fun gapMs(waiting: Int, uniform: Double): Long = (-meanGapMs(waiting) * ln(1.0 - uniform)).toLong()

        /** The mean gap of a move back while [waiting] chats are left: an hour divided between them, between 30 seconds and 5 minutes. */
        fun backMeanGapMs(waiting: Int): Long = (BACK_SPREAD_MS / waiting.coerceAtLeast(1)).coerceIn(BACK_MIN_MEAN_MS, BACK_MAX_MEAN_MS)

        /** A gap of a move back drawn like [gapMs] from the mean [backMeanGapMs], never under 30 seconds. */
        fun backGapMs(waiting: Int, uniform: Double): Long = (-backMeanGapMs(waiting) * ln(1.0 - uniform)).toLong().coerceAtLeast(BACK_MIN_MEAN_MS)
    }
}

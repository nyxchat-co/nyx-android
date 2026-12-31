package com.nyx.nyxchat.data.attachments.transfer

import com.nyx.nyxchat.domain.whistle.ChatSpacing
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random

/** How a turn ended, which sets what the line does next. */
enum class TurnEnd {
    /** It did not use the network. */
    UNUSED,

    /** It was cut off, by the app leaving or the lock: nothing is learned from it. */
    STOPPED,

    /** What it set out to do went through. */
    MOVED,

    /** Its link did not come up, or something it set out to do did not go. */
    FAILED,
}

/**
 * The one queue for work that dials an account of its own without the person asking for that one chat: the transfer turns
 * ([WhistleTransfers]) and the deletes of fetched blobs ([WhistleBlobDeletes]). One runs at a time, and each begins no
 * sooner than a gap of 2 to 30 s ([ChatSpacing.drawGapMs]) after the one before it ended. The time that has passed since
 * counts, so a turn that comes later does not wait again.
 *
 * A turn that failed pauses the whole line, for a time drawn at random between 30 and 120 s. Each further failure in a row
 * doubles the two bounds, up to 5 and 10 min, and a turn that moved something starts them again. What the person does by
 * hand in a chat takes no turn, so it waits for none of this.
 */
@Singleton
class DialTurns internal constructor(
    private val spacing: ChatSpacing,
    private val random: Random = Random.Default,
    private val clock: () -> Long,
) {
    @Inject
    constructor(spacing: ChatSpacing) : this(spacing, clock = { System.nanoTime() / 1_000_000 })

    private val lock = Mutex()

    /** When the last turn that used the network ended, or when something else last used it; null before either. */
    @Volatile private var since: Long? = null

    /** How many turns in a row have failed. */
    private var failures = 0

    /** Until when the line stands still after a failed turn. */
    private var pausedUntil: Long? = null

    /** Something else has just used the network, such as the main account: the next turn waits a gap from now. */
    fun owe() {
        since = clock()
    }

    /** Runs [block] once no other turn runs, a gap after the last one and after what a failed turn asked the line to wait. */
    suspend fun take(block: suspend () -> TurnEnd) = lock.withLock {
        awaitLine()
        var end = TurnEnd.STOPPED
        try {
            end = block()
        } finally {
            ended(end)
        }
    }

    /** When to come back after a wait of at least [atLeast]: drawn at random, up to twice as long, so no return keeps a beat. */
    fun drawReturn(atLeast: Long): Long = atLeast + random.nextLong(atLeast + 1)

    private suspend fun awaitLine() {
        val gap = spacing.drawGapMs()
        // Looked at again after the wait: something else may have used the network meanwhile
        while (true) {
            val now = clock()
            val wait = maxOf(since?.let { it + gap - now } ?: 0L, pausedUntil?.let { it - now } ?: 0L)
            if (wait <= 0) return
            delay(wait)
        }
    }

    private fun ended(end: TurnEnd) {
        if (end == TurnEnd.UNUSED) return
        since = clock()
        if (end == TurnEnd.MOVED) {
            failures = 0
            pausedUntil = null
        } else if (end == TurnEnd.FAILED) {
            val doubled = failures.coerceAtMost(MAX_DOUBLINGS)
            failures = doubled + 1
            val from = (PAUSE_FROM_MS shl doubled).coerceAtMost(LONGEST_PAUSE_FROM_MS)
            val to = (PAUSE_TO_MS shl doubled).coerceAtMost(LONGEST_PAUSE_TO_MS)
            pausedUntil = clock() + random.nextLong(from, to + 1)
        }
    }

    private companion object {
        /** The bounds of the pause after one failed turn, and the longest the two grow to. */
        const val PAUSE_FROM_MS = 30_000L
        const val PAUSE_TO_MS = 120_000L
        const val LONGEST_PAUSE_FROM_MS = 300_000L
        const val LONGEST_PAUSE_TO_MS = 600_000L

        /** Past this many doublings both bounds are at their longest. */
        const val MAX_DOUBLINGS = 4
    }
}

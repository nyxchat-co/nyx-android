package com.nyx.nyxchat.desktop.shell

import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/** What the person last did at the keyboard or mouse. */
fun interface IdleSource {
    fun idleMillis(): Long
}

/**
 * Locks an open session when the person has been away [idleLimitMs], when the operating system's own session locks, and when the
 * computer slept. It never looks at a session that is not open, so it cannot lock the Welcome screen, and it never locks while
 * [holdsSession]: a call, a voice note or the join of a linked device would end with the vault closing under it. The limit is asked
 * for at each check, so a change in Settings counts at once. A check that fails locks, and the loop goes on. Sleep shows as the wall clock
 * running on while the monotonic one, which stops in sleep on every system, did not. A sleep during a call is remembered and locks
 * once the hold is over.
 */
class LockWatcher(
    private val idle: IdleSource,
    private val systemLocked: () -> Boolean,
    private val sessionOpen: () -> Boolean,
    private val holdsSession: () -> Boolean,
    private val idleLimitMs: () -> Long,
    private val wallClock: () -> Long,
    private val monotonicClock: () -> Long,
    private val lock: () -> Unit,
) {
    private var lastWall = wallClock()
    private var lastMonotonic = monotonicClock()
    private var slept = false

    fun check() {
        try {
            evaluate()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Logger.w(TAG, "The idle check failed, locking: ${e.javaClass.simpleName}")
            slept = false
            lock()
        }
    }

    private fun evaluate() {
        val wall = wallClock()
        val monotonic = monotonicClock()
        if ((wall - lastWall) - (monotonic - lastMonotonic) > SLEEP_GAP_MS) slept = true
        lastWall = wall
        lastMonotonic = monotonic
        if (!sessionOpen()) {
            slept = false
            return
        }
        if (holdsSession()) return
        if (slept || systemLocked() || idle.idleMillis() >= idleLimitMs()) {
            slept = false
            lock()
        }
    }

    suspend fun run() {
        while (true) {
            delay(POLL_MS)
            check()
        }
    }

    companion object {
        private const val TAG = "LockWatcher"
        const val POLL_MS = 5_000L
        const val SLEEP_GAP_MS = 15_000L
    }
}

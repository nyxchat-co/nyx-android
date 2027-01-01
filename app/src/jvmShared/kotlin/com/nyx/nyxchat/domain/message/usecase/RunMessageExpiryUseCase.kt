package com.nyx.nyxchat.domain.message.usecase

import com.nyx.nyxchat.domain.auth.EngagedCallHook
import com.nyx.nyxchat.domain.auth.SessionOpenWaiting
import com.nyx.nyxchat.domain.auth.SessionUsableCheck
import com.nyx.nyxchat.domain.auth.usableOrFalse
import com.nyx.nyxchat.domain.gcall.GroupCallRepository
import com.nyx.nyxchat.domain.gcall.GroupCallRules
import com.nyx.nyxchat.domain.group.PendingGroupFrameBuffer
import com.nyx.nyxchat.domain.repository.MessageLifetimeRepository
import com.nyx.nyxchat.domain.storage.StorageClock
import com.nyx.nyxchat.utils.logging.Logger
import dagger.Lazy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Runs the lifetimes of messages while the app is unlocked: the disappearing-messages sweep and the
 * clean-up of view-once items (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet").
 *
 * There is no background job and no alarm: without the PIN there is no database key, so nothing can
 * be deleted. The work starts when the signed-in shell opens (the session open is awaited), and
 * - starts the clocks that copies of our own messages from another device were filed without,
 * - sweeps at once, which is what finishes a deadline that passed while the process was dead or the
 *   app locked,
 * - then waits for the earliest `expires_at` and sweeps when it comes, again whenever that moves
 *   (a send settles, a chat is read),
 * - consumes the view-once items with no use left, as the backlog shows up,
 * - drops the group frames that waited for a roster longer than they may,
 * - ends the group calls whose room has expired, which blanks their secrets.
 *
 * The wait is made of slices of at most [WAKE_SLICE_MS] against the wall clock, so a phone that slept
 * through a deadline sweeps within a slice of waking. A message held back by an item in transfer is
 * tried again every [HELD_BACK_RETRY_MS]. Each step checks that the session is still usable and ends
 * the work if not, since a locked app has no key: the next unlock builds the shell, and this, again.
 * The use case is a `dagger.Lazy` consumer, so building it reaches no database.
 */
class RunMessageExpiryUseCase @Inject constructor(
    private val session: SessionOpenWaiting,
    private val usable: SessionUsableCheck,
    private val lifetimes: Lazy<MessageLifetimeRepository>,
    private val clock: StorageClock,
    private val pendingGroupFrames: Lazy<PendingGroupFrameBuffer>,
    private val groupCalls: Lazy<GroupCallRepository>,
    private val engagedCall: EngagedCallHook,
) {

    suspend operator fun invoke() {
        session.waitUntilSessionOpen()
        if (!sessionUsable()) return
        coroutineScope {
            launch { watchExpiry() }
            launch { watchViewOnce() }
            launch { prunePendingGroupFrames() }
            launch { expireGroupCalls() }
        }
    }

    /** Group frames held for a roster that never came age out at each unlock, whether or not a roster or a message arrives. */
    private suspend fun prunePendingGroupFrames() {
        try {
            pendingGroupFrames.get().pruneExpired()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "Held group frames not pruned: ${e.javaClass.simpleName}")
        }
    }

    /** Not during a call, which may be one of them; the next unlock comes back to it. */
    private suspend fun expireGroupCalls() {
        if (engagedCall.isCallEngaged.value) return
        try {
            val now = clock.nowMillis()
            groupCalls.get().expire(now - GroupCallRules.ROOM_LIFETIME_MS, now)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "Group calls not expired: ${e.javaClass.simpleName}")
        }
    }

    private suspend fun watchExpiry() {
        try {
            // Ahead of the first sweep: a copy of our own message that was filed with no clock has none to wake it
            lifetimes.get().startMissingClocks()
            lifetimes.get().observeNextExpiry().distinctUntilChanged().collectLatest { next ->
                if (next == null) return@collectLatest
                while (true) {
                    waitUntil(next)
                    if (!sessionUsable()) return@collectLatest
                    val result = lifetimes.get().expireDue()
                    if (result.heldBack == 0) return@collectLatest
                    delay(HELD_BACK_RETRY_MS)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The type only. The next unlock builds the shell, and this, again.
            Logger.e(TAG, "Message expiry ended: ${e.javaClass.simpleName}")
        }
    }

    private suspend fun watchViewOnce() {
        try {
            lifetimes.get().observeViewOnceBacklog().filter { it > 0 }.collectLatest {
                if (!sessionUsable()) return@collectLatest
                lifetimes.get().consumeViewOnceBacklog()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "View-once clean-up ended: ${e.javaClass.simpleName}")
        }
    }

    /** Returns once the wall clock reaches [time], in slices so a sleep that stopped the timer is caught up. */
    private suspend fun waitUntil(time: Long) {
        while (true) {
            val remaining = time - clock.nowMillis()
            if (remaining <= 0) return
            delay(minOf(remaining, WAKE_SLICE_MS))
        }
    }

    private fun sessionUsable(): Boolean = usable.usableOrFalse()

    companion object {
        private const val TAG = "MESSAGE_LIFETIME"

        /** The longest single wait before the wall clock is read again. */
        const val WAKE_SLICE_MS = 30_000L

        /** How often a message held back by a transfer is tried again. */
        const val HELD_BACK_RETRY_MS = 30_000L
    }
}

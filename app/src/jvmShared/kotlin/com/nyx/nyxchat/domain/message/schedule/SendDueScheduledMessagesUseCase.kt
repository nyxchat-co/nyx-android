package com.nyx.nyxchat.domain.message.schedule

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.domain.auth.SessionUsableCheck
import com.nyx.nyxchat.domain.auth.firstOrRefusal
import com.nyx.nyxchat.domain.auth.usableOrFalse
import com.nyx.nyxchat.domain.whistle.ChatSpacing
import com.nyx.nyxchat.domain.whistle.SentByItself
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Sends the scheduled messages whose time has come, oldest time first, each through the normal
 * send path ([ScheduledMessageRepository.sendScheduled]). It runs at an unlock, when the alarm goes
 * off and when the WorkManager fallback runs, and each of them may find nothing to do.
 *
 * **The session gate.** A pass checks `sessionUsable` ([SessionUsableCheck]) before it reaches the
 * repository, which is behind `dagger.Lazy`, so a wake of a process with no PIN opens neither
 * SQLCipher nor Navia, sends nothing and leaves every row as it is for the next unlock.
 *
 * **Order.** The due rows go one at a time in the order of their times, and each is stamped one
 * millisecond after the one before, so the chat reads in the order they were scheduled to leave.
 * The chat's disappearing-message timer is read by the send, so the lifetime a message carries is the chat's setting at
 * send time, not the one of the day it was scheduled.
 *
 * One pass at a time ([lock]); the claim of a row is a compare-and-set, so a "Send now" that races a
 * pass sends it once.
 *
 * After every pass the alarm is armed again for the next time, so one that fired a moment early, or
 * a row that was moved meanwhile, leaves an alarm behind.
 */
@Singleton
class SendDueScheduledMessagesUseCase(
    private val session: SessionUsableCheck,
    private val scheduled: () -> ScheduledMessageRepository,
    private val alarm: ScheduledSendAlarm,
    private val clock: ScheduleClock,
    private val spacing: ChatSpacing = ChatSpacing.None,
) {
    @Inject
    constructor(
        session: SessionUsableCheck,
        scheduled: dagger.Lazy<ScheduledMessageRepository>,
        alarm: ScheduledSendAlarm,
        clock: ScheduleClock,
        spacing: ChatSpacing,
    ) : this(session, { scheduled.get() }, alarm, clock, spacing)

    /** One pass at a time; a pass at Maximum waits between chats without keeping "Send now" out. */
    private val passLock = Mutex()

    /** A claim and its stamp. */
    private val lock = Mutex()

    /** The stamp the last claim took, so the next one is later whatever the clock says. */
    private var lastStamp = 0L

    /**
     * Runs one pass.
     *
     * @return how many messages it claimed, or null when the session was not usable and nothing was touched
     */
    suspend operator fun invoke(): Int? {
        if (!usable()) return null
        // Due messages leave by themselves, so their attachments wait their turn on a mailbox
        return withContext(SentByItself()) { passLock.withLock { pass() } }
    }

    private suspend fun pass(): Int {
        val repository = scheduled()
        var claimed = 0
        // Messages due together in several chats go a gap apart at Maximum, a chat's own together
        val chats = repository.dueMessages(clock.now()).groupBy { it.conversationId }.values.toList()
        val spread = spacing.isMaximum && chats.size > 1
        // Should the process end during a gap, the alarm brings the rest
        if (spread) alarm.arm(clock.now() + chats.size * AppConstants.Mailbox.CATCH_UP_GAP_MAX_MS)
        // A lock ends the pass, so no further gap is waited for
        var locked = false
        spacing.inTurn(chats, { it.first().senderId }, stopped = { locked }) { chat ->
            lock.withLock {
                // Read again after a gap: one may have been sent, moved or deleted meanwhile
                val still = if (spread) repository.dueMessages(clock.now()).mapTo(HashSet()) { it.id } else null
                for (message in chat) {
                    if (!usable()) {
                        locked = true
                        break
                    }
                    if (still != null && message.id !in still) continue
                    if (sent(repository, message.id)) claimed++
                }
            }
        }
        lock.withLock { rearm(repository) }
        return claimed
    }

    /**
     * Sends [messageId] now, whatever its time ("Send now"), under the same lock and stamps.
     *
     * @return whether this call claimed it; false when it was sent or deleted meanwhile, or the session is not usable
     */
    suspend fun sendNow(messageId: String): Boolean {
        if (!usable()) return false
        return lock.withLock {
            val repository = scheduled()
            sent(repository, messageId).also { rearm(repository) }
        }
    }

    /** Claims and sends [messageId]; false when it was sent or deleted meanwhile. */
    private suspend fun sent(repository: ScheduledMessageRepository, messageId: String): Boolean = repository.sendScheduled(messageId, nextStamp()) != null

    private fun usable(): Boolean = session.usableOrFalse()

    private fun nextStamp(): Long = maxOf(clock.now(), lastStamp + 1).also { lastStamp = it }

    private suspend fun rearm(repository: ScheduledMessageRepository) {
        try {
            val next = repository.observeNextScheduledAt().firstOrRefusal()
            if (next == null) alarm.cancel() else alarm.arm(next)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The type only: a throwable handed to Logger reaches logcat unsanitised in debug builds
            Logger.w(TAG, "Alarm not set again: ${e.javaClass.simpleName}")
        }
    }

    private companion object {
        const val TAG = "SendDueScheduled"
    }
}

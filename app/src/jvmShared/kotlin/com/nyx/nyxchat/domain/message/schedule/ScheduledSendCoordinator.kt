package com.nyx.nyxchat.domain.message.schedule

import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Keeps the scheduled sends following the session. While a PIN has opened one and Navia is
 * open it sends what came due while the app was locked or closed, in order
 * ([SendDueScheduledMessagesUseCase]), and then keeps the alarm on the earliest time of the rows
 * that are left ([ScheduledSendAlarm]), through every schedule, move, send and delete, and a chat's
 * deletion, which take their rows with them. While the session stays open it also waits for that time
 * itself and sends at it, so a device that grants no exact alarm does not leave an unlocked app to
 * the fallback job's timing. A reboot clears the system's alarm and locks the
 * session; the next unlock arms it again from the rows, and sends what came due meanwhile.
 *
 * Started by the Application, where it builds nothing: the repository and the use case are behind
 * `dagger.Lazy`, and nothing here touches the database until the session is open
 * ([AuthenticationStateManager.waitUntilSessionOpen]). A lock ends the session's collection; the
 * alarm stays armed, and goes off to find the session unusable and do nothing.
 */
@Singleton
class ScheduledSendCoordinator @Inject constructor(
    private val auth: AuthenticationStateManager,
    private val scheduled: dagger.Lazy<ScheduledMessageRepository>,
    private val sendDue: dagger.Lazy<SendDueScheduledMessagesUseCase>,
    private val alarm: ScheduledSendAlarm,
    private val clock: ScheduleClock,
    @ApplicationScope private val scope: CoroutineScope,
) {
    private val started = AtomicBoolean(false)

    /** Starts following the session; a second call does nothing. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun start() {
        if (!started.compareAndSet(false, true)) return
        scope.launch {
            combine(auth.isAuthenticated, auth.isLocked) { authenticated, locked -> authenticated && !locked }
                .distinctUntilChanged()
                .collectLatest { open -> if (open) followSession() }
        }
    }

    private suspend fun followSession() {
        try {
            auth.waitUntilSessionOpen()
            sendDue.get()()
            scheduled.get().observeNextScheduledAt().distinctUntilChanged().collectLatest { next ->
                if (next == null) {
                    alarm.cancel()
                } else {
                    alarm.arm(next)
                    sendAt(next)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The type only: a throwable handed to Logger reaches logcat unsanitised in debug builds
            Logger.e(TAG, "Scheduled sends not followed: ${e.javaClass.simpleName}")
        }
    }

    /**
     * While the session is open the process sends at [at] itself, whether the system's alarm can be
     * exact or not: the fallback job runs when the platform lets it, which may be long after. A newer
     * next time restarts the wait. The pass is its own job in the application scope, since the claim of
     * its first row changes the next time and that restart must not cancel the send it follows.
     */
    private suspend fun sendAt(at: Long) {
        while (true) {
            val wait = at - clock.now()
            if (wait <= 0) break
            delay(wait)
        }
        try {
            scope.async { sendDue.get()() }.await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // One failed pass does not end the following of the rows: the next change, or the alarm, tries again
            Logger.w(TAG, "Scheduled send pass failed: ${e.javaClass.simpleName}")
        }
    }

    private companion object {
        const val TAG = "ScheduledSend"
    }
}

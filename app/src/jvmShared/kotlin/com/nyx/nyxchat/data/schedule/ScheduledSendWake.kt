package com.nyx.nyxchat.data.schedule

import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.auth.SessionUsableCheck
import com.nyx.nyxchat.domain.auth.usableOrFalse
import com.nyx.nyxchat.domain.message.schedule.SendDueScheduledMessagesUseCase
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What runs when the system wakes the app for a scheduled send: the alarm's broadcast
 * ([ScheduledSendReceiver]) and the fallback job ([ScheduledSendWorker]).
 *
 * The use case is behind `dagger.Lazy`, and the session is checked first, so a process the system
 * started with no PIN builds nothing that holds a key, opens no database and sends nothing: what
 * came due while the app was locked is sent at the next unlock.
 */
@Singleton
class ScheduledSendWake @Inject constructor(
    private val session: SessionUsableCheck,
    private val sendDue: dagger.Lazy<SendDueScheduledMessagesUseCase>,
    @ApplicationScope private val scope: CoroutineScope,
) {
    /**
     * The alarm's broadcast: one pass in the application scope, which a broadcast ending does not
     * cancel, and a wait for it of at most [BROADCAST_WAIT_MS], since a receiver has about ten
     * seconds before the system calls it hung. A pass still running then goes on without it. A pass
     * that fails (the lock closing the database under it, say) ends here, logged: a broadcast has
     * no handler for it, and the rows it did not reach wait for the next unlock.
     */
    suspend fun onAlarm() {
        if (!usable()) return
        try {
            val pass = startPass()
            withTimeoutOrNull(BROADCAST_WAIT_MS) { pass.await() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The type only: a throwable handed to Logger reaches logcat unsanitised in debug builds
            Logger.w(TAG, "Scheduled send pass failed: ${e.javaClass.simpleName}")
        }
    }

    /**
     * The fallback job: one pass, awaited whole. The pass runs in the application scope and the job
     * only waits for it, so the job being stopped, which re-arming the alarm does to a unique job
     * that is running, never cancels a send half way.
     *
     * @return false when the pass failed and the job should be tried again
     */
    suspend fun run(): Boolean {
        if (!usable()) return true
        return try {
            startPass().await()
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }

    /** One pass in the application scope: whoever waits for it can stop waiting without ending it. */
    private fun startPass(): Deferred<Int?> = scope.async { sendDue.get()() }

    private fun usable(): Boolean = session.usableOrFalse()

    companion object {
        /** How long the broadcast waits for its pass. */
        const val BROADCAST_WAIT_MS = 8_000L

        private const val TAG = "ScheduledSendWake"
    }
}

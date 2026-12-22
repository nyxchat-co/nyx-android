package com.nyx.nyxchat.domain.security

import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.auth.LockDeadlineCheck
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What runs when the system delivers the lock alarm ([AppLockAlarm]): the deadline check, then a
 * wait for the close of the session (the socket, the database passphrase and Navia, not just
 * the `isAuthenticated` flag), so the process is not given up (and the close not cut off)
 * between the lock and the zeroing of the keys.
 *
 * The check is the one every entry point runs ([LockDeadlineCheck]): it locks only when the
 * deadline of the current trip to the background has passed. A process the system started for the
 * alarm has never been backgrounded and has no session, so there it does nothing.
 */
@Singleton
class AppLockAlarmHandler
@Inject
constructor(
    private val deadlineCheck: LockDeadlineCheck,
    private val authenticationStateManager: AuthenticationStateManager,
) {
    companion object {
        private const val TAG = "AppLockAlarmHandler"

        /**
         * How long the broadcast waits for the close. A receiver has about ten seconds before the
         * system calls it hung; the close normally takes well under one.
         */
        const val CLOSE_WAIT_MS = 8_000L
    }

    /** Runs the deadline check and returns once the session is closed, or after [CLOSE_WAIT_MS]. */
    suspend fun onAlarm() {
        if (!deadlineCheck.lockIfDeadlinePassed()) return
        Logger.i(TAG, "Lock alarm: session locked, waiting for the close")
        withTimeoutOrNull(CLOSE_WAIT_MS) { authenticationStateManager.awaitLockClose() }
    }
}

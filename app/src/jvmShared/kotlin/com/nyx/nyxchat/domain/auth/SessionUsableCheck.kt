package com.nyx.nyxchat.domain.auth

import kotlinx.coroutines.CancellationException

/**
 * `sessionUsable` (`docs/protocols/push.md`, "What a woken app does") for work that runs outside a screen the user is
 * looking at, such as the attachment transfer jobs (`docs/protocols/attachments.md`, "On the device"). `AppLockObserver`
 * implements it, and the jobs reach it through this port, so `data/` stays off `ui/`.
 *
 * Building it builds nothing that holds a key: the Application already builds `AppLockObserver` at
 * every process start.
 */
fun interface SessionUsableCheck {
    /**
     * Locks the session now when its lock deadline has passed and no lock ran yet, the way
     * [LockDeadlineCheck.lockIfDeadlinePassed] does, then reports whether the session is usable:
     * Navia is open, the session is authenticated and not locked, and the deadline has not passed.
     * A process the system started for a job, with no PIN entered in it, reads false.
     *
     * Safe to call from any thread.
     */
    fun checkSessionUsable(): Boolean
}

/** [SessionUsableCheck.checkSessionUsable], with a check that throws read as "not usable". */
fun SessionUsableCheck.usableOrFalse(): Boolean = try {
    checkSessionUsable()
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    false
}

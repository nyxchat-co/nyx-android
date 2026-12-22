package com.nyx.nyxchat.domain.auth

/**
 * The app-lock deadline check of the mediator socket (`docs/protocols/push.md`, "What a woken app does"), which acts
 * with the keys on threads of its own, in the background too: each dial attempt and each inbound
 * frame runs it before it uses a key. `AppLockObserver` implements it, and the socket reaches it
 * through this port, so `data/` stays off `ui/`.
 *
 * It covers the gap the deadline timer leaves after a deep sleep: the timer re-reads the clock only
 * every `APP_LOCK_DEADLINE_RECHECK_MS` of awake time, while a network that comes back on wake can
 * redial, and a socket can deliver, before that.
 */
fun interface LockDeadlineCheck {
    /**
     * Locks the session now when its lock deadline has passed and no lock ran yet
     * ([AuthenticationStateManager.onLocked]): the session is locked when this returns, the login
     * screen is queued, and the close follows on the main thread.
     *
     * Safe to call from any thread and under the caller's own locks: the lock only flips state and
     * launches its close.
     *
     * @return true while the session is closing or closed after a lock: locked, with no engaged
     *   call to defer the close ([AuthenticationStateManager.isClosingAfterLock]). Nothing new
     *   starts on such a session; a frame already being decoded carries on, as main-lane
     *   deliveries are stored and receipted until the close. False while the session runs
     *   unlocked, including at login while Navia is still opening, and while an engaged call holds
     *   a locked session open.
     */
    fun lockIfDeadlinePassed(): Boolean
}

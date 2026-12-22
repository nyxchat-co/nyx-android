package com.nyx.nyxchat.domain.security

import com.nyx.nyxchat.constants.AppConstants
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Decides whether the app must re-lock after a spell in the background.
 *
 * Threat model
 * - Asset: everything behind the PIN — decrypted conversations, contact DIDs, the mediator
 *   session.
 * - Threat actor: someone with brief physical access to an unlocked, unattended handset —
 *   a border officer, a colleague, a housemate, a thief who grabs a phone mid-use.
 * - Attack vector: the app is left running in the background and resumed later straight into
 *   an authenticated session, because nothing ever re-asserted the PIN.
 * - Severity: HIGH (OWASP MASVS-AUTH-2 — the app must re-authenticate after inactivity;
 *   CWE-613 Insufficient Session Expiration).
 *
 * This class is deliberately pure: no Android types, no clock of its own, no state. The
 * caller supplies both timestamps, which keeps the rule exhaustively testable and lets
 * [com.nyx.nyxchat.ui.security.AppLockObserver] feed it a monotonic clock rather than the
 * user-settable wall clock.
 */
@Singleton
class AppLockPolicy
@Inject
constructor() {
    /**
     * @param backgroundedAt the monotonic timestamp captured when the process last went to
     *   the background, or `null` if it has not been backgrounded during this process
     *   lifetime (a cold start). `null` never locks — see below.
     * @param now the current reading of the same monotonic clock.
     * @param timeoutMs how long the app may stay backgrounded before it locks. Defaults to
     *   [AppConstants.Security.APP_LOCK_TIMEOUT_MS]; passed in so the future Settings screen
     *   can override it per user without touching this rule.
     * @return true when the caller must expire the session and send the user to the PIN screen.
     */
    fun shouldLock(
        backgroundedAt: Long?,
        now: Long,
        timeoutMs: Long = AppConstants.Security.APP_LOCK_TIMEOUT_MS,
    ): Boolean {
        // Cold start: the process has never been backgrounded, so there is nothing to
        // re-lock. Whether the user needs to authenticate at all is decided by
        // NavigationViewModel's start destination, not here. A process the system restarts from
        // the recents screen opens on it too: MainActivity restores no state an earlier process
        // saved (ui/security/ProcessInstanceState).
        if (backgroundedAt == null) return false

        // Fail secure. A monotonic clock should never run backwards, so this means either a
        // caller bug or a clock the attacker controls — lock instead of trusting it.
        if (now < backgroundedAt) return true

        return now - backgroundedAt >= timeoutMs
    }

    /**
     * How long is left until [shouldLock] turns true for a process backgrounded at
     * [backgroundedAt]: 0 exactly when it is true, so a timer waiting this long lands on the
     * deadline and not a millisecond before it.
     *
     * Computed as a difference rather than as `backgroundedAt + timeoutMs`, which a long timeout
     * would overflow into the past.
     *
     * @param backgroundedAt the monotonic timestamp captured when the process last went to the
     *   background.
     * @param now the current reading of the same monotonic clock.
     * @param timeoutMs as for [shouldLock].
     */
    fun timeUntilLock(
        backgroundedAt: Long,
        now: Long,
        timeoutMs: Long = AppConstants.Security.APP_LOCK_TIMEOUT_MS,
    ): Long {
        if (shouldLock(backgroundedAt, now, timeoutMs)) return 0L
        return timeoutMs - (now - backgroundedAt)
    }
}

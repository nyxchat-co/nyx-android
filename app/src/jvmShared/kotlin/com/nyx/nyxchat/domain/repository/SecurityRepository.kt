package com.nyx.nyxchat.domain.repository

import com.nyx.nyxchat.domain.auth.model.PinAttemptInfo
import com.nyx.nyxchat.domain.model.AuthenticationResult
import kotlinx.coroutines.flow.Flow

/** What a PIN change did. */
enum class PinChange {
    CHANGED,

    /** The PIN changed, and a duress PIN that was set is gone: a PIN change always turns it off. */
    CHANGED_DURESS_PIN_CLEARED,

    /** The current PIN is wrong, or the attempts are locked out. */
    INCORRECT_CURRENT,
}

/** What setting or turning off the duress PIN did. */
enum class DuressPinChange {
    DONE,

    /** The current PIN is wrong, or the attempts are locked out. */
    INCORRECT_CURRENT,

    /** The duress PIN is the PIN itself. */
    SAME_AS_PIN,

    /** The duress PIN is not typed the way the PIN is. */
    INVALID,
}

/**
 * Repository interface for security-related operations using domain models
 */
interface SecurityRepository {
    /**
     * Verify PIN
     */
    suspend fun verifyPin(pin: String): AuthenticationResult

    /**
     * Update PIN. A change always turns the duress PIN off ([PinChange.CHANGED_DURESS_PIN_CLEARED]
     * says so when one was set).
     */
    suspend fun updatePin(
        currentPin: String,
        newPin: String,
    ): PinChange

    /**
     * True when a duress PIN is set. Readable only while the session holds the data keys, so the
     * answer is "no" at the login screen; ask it after a PIN step-up.
     */
    suspend fun isDuressPinSet(): Boolean

    /**
     * True when the app turned the duress PIN off by itself, in the vault's move to another key, and
     * the person has not confirmed it yet. False while the session holds no data keys, and in a session
     * that a fingerprint opened until the PIN is typed.
     */
    suspend fun isDuressPinDropped(): Boolean

    /** The person confirmed that the duress PIN is off. */
    suspend fun acknowledgeDuressPinDropped()

    /**
     * Sets the duress PIN: a second PIN that, typed where a PIN is checked, erases the app on this
     * phone for good. [currentPin] is re-verified, and counts toward the same lockout as any PIN.
     */
    suspend fun setDuressPin(
        currentPin: String,
        duressPin: String,
    ): DuressPinChange

    /** Turns the duress PIN off. [currentPin] is re-verified, as in [setDuressPin]. */
    suspend fun clearDuressPin(currentPin: String): DuressPinChange

    /**
     * Enable/disable biometrics
     */
    suspend fun setBiometricsEnabled(enabled: Boolean)

    /**
     * Check if device is compromised (rooted/jailbroken)
     */
    suspend fun checkDeviceIntegrity(): Boolean

    /**
     * Get PIN attempt information as a flow
     */
    fun getPinAttemptInfo(): Flow<PinAttemptInfo>

    /**
     * Ends a PIN lockout in its last second, keeping the failed-attempt counts.
     */
    suspend fun clearExpiredLockout()

    /**
     * How long the app may stay backgrounded before it re-locks, in milliseconds.
     *
     * Non-suspending by design: `AppLockObserver` has to answer "lock or not" inside a process
     * lifecycle callback, before the frame that would show authenticated content. See
     * [com.nyx.nyxchat.domain.security.usecase.GetAppLockTimeoutUseCase].
     *
     * @return the persisted choice, or [com.nyx.nyxchat.constants.AppConstants.Security.APP_LOCK_TIMEOUT_MS]
     *   when the user has never picked one.
     */
    fun getAppLockTimeoutMs(): Long

    /**
     * Persist how long the app may stay backgrounded before it re-locks.
     */
    suspend fun setAppLockTimeoutMs(timeoutMs: Long)
}

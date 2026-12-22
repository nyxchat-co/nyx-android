package com.nyx.nyxchat.data.security

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.local.preferences.UserPreferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import java.time.Duration
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Manages PIN attempt tracking and lockout logic.
 *
 * This class implements a progressive lockout strategy where users are locked out
 * for increasing durations after multiple failed PIN attempts. The lockout durations
 * increase with each subsequent lockout to discourage brute force attacks.
 *
 * Features:
 * - Tracks failed PIN attempts
 * - Implements progressive lockout durations
 * - Provides lockout status and remaining time
 * - Resets attempts on successful authentication
 *
 * The lockout runs on the [MonotonicClock], never on the wall clock: the date and time settings
 * cannot shorten it. A reboot restarts the monotonic time, so a lockout still running when the
 * device booted again starts over at its full length (see [reanchorAfterReboot]); a reboot never
 * shortens a lockout either. A lockout that has run out is ended in the stored attempts at the
 * first read that finds it so ([settledInfo]), so the reboot after it does not start it again.
 *
 * An attempt is counted before the PIN is checked ([reserveAttempt]) and written with `commit()`,
 * so a process killed in the middle of the check has still used its attempt. An attempt that
 * cannot be written is not counted, and the PIN is not checked.
 *
 * @property userPreferences Storage for PIN attempt information
 * @property clock The time the lockout is measured on
 */
@Singleton
class PinAttemptManager
@Inject
constructor(
    private val userPreferences: UserPreferences,
    private val clock: MonotonicClock,
) {
    companion object {
        private const val MAX_ATTEMPTS = AppConstants.Security.MAX_PIN_ATTEMPTS
        private val LOCKOUT_DURATIONS =
            listOf(
                Duration.ofMillis(AppConstants.Security.LockoutDurations.FIRST_LOCKOUT_MS),
                Duration.ofMillis(AppConstants.Security.LockoutDurations.SECOND_LOCKOUT_MS),
                Duration.ofMillis(AppConstants.Security.LockoutDurations.THIRD_LOCKOUT_MS),
                Duration.ofMillis(AppConstants.Security.LockoutDurations.FOURTH_LOCKOUT_MS),
                Duration.ofMillis(AppConstants.Security.LockoutDurations.FINAL_LOCKOUT_MS),
            )
    }

    /**
     * The PIN attempts as stored.
     *
     * @property failedAttempts Number of failed attempts in current lockout cycle
     * @property totalFailedAttempts Total number of failed attempts across all lockout cycles
     * @property lockoutEndElapsedMs When the current lockout ends, on the [MonotonicClock]'s
     *   elapsed time of the boot [bootCount] names; meaningless while [lockoutDurationMs] is 0
     * @property lockoutDurationMs How long the current lockout is (0 if not locked out)
     * @property bootCount The device's boot count when the lockout was set or last re-anchored
     */
    data class AttemptInfo(
        val failedAttempts: Int = 0,
        val totalFailedAttempts: Int = 0,
        val lockoutEndElapsedMs: Long = 0,
        val lockoutDurationMs: Long = 0,
        val bootCount: Int = 0,
    ) {
        val remainingAttempts: Int
            get() = MAX_ATTEMPTS - (failedAttempts % MAX_ATTEMPTS)
    }

    /** The attempts and how much of the lockout is left at the moment they were read. */
    data class AttemptStatus(
        val info: AttemptInfo,
        val remainingLockoutMs: Long,
    ) {
        val failedAttempts: Int get() = info.failedAttempts
        val totalFailedAttempts: Int get() = info.totalFailedAttempts
        val remainingAttempts: Int get() = info.remainingAttempts
        val isLockedOut: Boolean get() = remainingLockoutMs > 0
        val remainingLockoutSeconds: Long get() = remainingLockoutMs / 1000
    }

    init {
        reanchorAfterReboot()
    }

    /**
     * A lockout that was running when the device rebooted can no longer be measured: the elapsed
     * time it was set on is gone. How much of it passed while the device was off is not known, so
     * it starts over at its full length, which only ever lengthens it. Runs once, when the process
     * starts, since a boot ends every process; after it the stored lockout belongs to this boot.
     * The write is `apply()`: a crash before it lands finds the same reboot at the next start.
     */
    private fun reanchorAfterReboot() {
        val info = userPreferences.currentPinAttemptInfo() ?: return
        if (info.lockoutDurationMs <= 0 || !startedBeforeThisBoot(info)) return
        userPreferences.setPinAttemptInfo(
            info.copy(
                lockoutEndElapsedMs = clock.elapsedRealtimeMs() + info.lockoutDurationMs,
                bootCount = clock.bootCount(),
            ),
            durable = false,
        )
    }

    /**
     * The boot count differs, or, when the system does not give one, the elapsed time is below
     * the point the lockout started at, which it cannot be within one boot.
     */
    private fun startedBeforeThisBoot(info: AttemptInfo): Boolean = clock.bootCount() != info.bootCount ||
        clock.elapsedRealtimeMs() < info.lockoutEndElapsedMs - info.lockoutDurationMs

    /**
     * The stored attempts, with a lockout that has run out ended: its duration and end are cleared
     * and the counts stay, as [clearExpiredLockout] leaves them. A lockout that ended on its own
     * in this boot would otherwise look like one still running at the next reboot, and start over
     * at its full length. The write is `apply()`: it is not needed for the answer, and a crash
     * before it lands leaves it to the next read. It lands only while the record is still the one
     * read here, so a settle that races a counted attempt never rolls it back.
     */
    private fun settledInfo(): AttemptInfo? {
        val info = userPreferences.currentPinAttemptInfo() ?: return null
        if (info.lockoutDurationMs <= 0 || statusOf(info).remainingLockoutMs > 0) return info
        val settled = info.copy(lockoutEndElapsedMs = 0, lockoutDurationMs = 0)
        // Only over the record this read: an attempt counted since stays
        return userPreferences.settlePinAttemptInfo(info, settled)
    }

    private fun statusOf(info: AttemptInfo?): AttemptStatus {
        val current = info ?: AttemptInfo()
        val remaining =
            if (current.lockoutDurationMs > 0) {
                // Never more than the lockout is long, so a stored end from another boot's time
                // cannot stretch it
                (current.lockoutEndElapsedMs - clock.elapsedRealtimeMs()).coerceIn(0, current.lockoutDurationMs)
            } else {
                0
            }
        return AttemptStatus(current, remaining)
    }

    /**
     * Flow that emits the current attempt status.
     *
     * Observers can use this to react to changes in attempt status, such as when a lockout begins
     * or ends. The time left is worked out when the flow is collected, so a collector that comes
     * back for it sees the time as it is then.
     */
    val attemptStatus: Flow<AttemptStatus> = userPreferences.getPinAttemptInfo()
        .onStart { settledInfo() }
        .map(::statusOf)

    /**
     * Counts one attempt, with the lockout it brings if it is the last one of the cycle, and
     * writes it synchronously. Call it before the PIN is checked: a right PIN then
     * [resetFailedAttempts], a wrong one has nothing more to record, and a check that says
     * nothing about the PIN ([refundAttempt]) takes the attempt back. A process that dies in the
     * middle keeps the attempt.
     *
     * The caller makes sure there is no lockout running, and serialises the calls: a reservation
     * between another's reservation and its refund would be undone by the refund.
     *
     * @return the attempts as they were before, which [refundAttempt] puts back, or `null` when
     *   the attempt could not be written to disk. Nothing is counted then, and the caller must not
     *   check the PIN: an attempt that exists only in memory would come back free after a kill.
     */
    suspend fun reserveAttempt(): AttemptInfo? {
        val before = settledInfo() ?: AttemptInfo()
        val newFailedAttempts = before.failedAttempts + 1
        val newTotalFailedAttempts = before.totalFailedAttempts + 1

        val shouldLockout = newFailedAttempts >= MAX_ATTEMPTS
        val lockoutDuration =
            if (shouldLockout) {
                val lockoutIndex =
                    (newTotalFailedAttempts / MAX_ATTEMPTS - 1)
                        .coerceIn(0, LOCKOUT_DURATIONS.size - 1)
                LOCKOUT_DURATIONS[lockoutIndex].toMillis()
            } else {
                0L
            }

        val written =
            userPreferences.setPinAttemptInfo(
                AttemptInfo(
                    failedAttempts = if (shouldLockout) 0 else newFailedAttempts,
                    totalFailedAttempts = newTotalFailedAttempts,
                    lockoutEndElapsedMs = if (shouldLockout) clock.elapsedRealtimeMs() + lockoutDuration else 0,
                    lockoutDurationMs = lockoutDuration,
                    bootCount = clock.bootCount(),
                ),
            )
        return if (written) before else null
    }

    /** Takes a reserved attempt back: the check could not run, so it says nothing about the PIN. */
    suspend fun refundAttempt(before: AttemptInfo) {
        userPreferences.setPinAttemptInfo(before)
    }

    /**
     * Resets all failed attempt counters on successful authentication.
     *
     * This should be called after a successful PIN verification to clear
     * the attempt history and remove any active lockouts.
     */
    suspend fun resetFailedAttempts() {
        userPreferences.setPinAttemptInfo(AttemptInfo())
    }

    /**
     * Ends a lockout in its last second, the one the login screen's countdown ends on
     * ([com.nyx.nyxchat.ui.login.LogInViewModel] calls this when `remainingLockoutSeconds` is down
     * to 1, which, as whole seconds round down, is anything under 2 s left), so the PIN typed next
     * is checked.
     *
     * The counts stay: [AttemptInfo.totalFailedAttempts] picks the next lockout's length, so five
     * more wrong PINs lock for the next step of the ladder (5 minutes, 30 minutes, 1 hour, then 24
     * hours). Only a right PIN clears them ([resetFailedAttempts]). Clearing the total here would
     * restart the ladder after every lockout and leave the 1-minute lockout as the only one.
     *
     * A lockout with more than its last second left, or none, changes nothing; one that has
     * already run out is ended by the read this makes ([settledInfo]), and is not reported.
     *
     * @return true when a lockout in its last second was ended
     */
    suspend fun clearExpiredLockout(): Boolean {
        val status = getAttemptStatus()

        if (!status.isLockedOut || status.remainingLockoutSeconds > 1) {
            return false
        }

        userPreferences.setPinAttemptInfo(status.info.copy(lockoutEndElapsedMs = 0, lockoutDurationMs = 0))
        return true
    }

    /** The attempts and the lockout time left, read now. */
    suspend fun getAttemptStatus(): AttemptStatus = statusOf(settledInfo())

    /**
     * Checks if the user is currently locked out.
     *
     * @return `true` if locked out, `false` otherwise
     */
    suspend fun isLockedOut(): Boolean = getAttemptStatus().isLockedOut

    /**
     * Gets the remaining lockout time in seconds.
     *
     * @return Remaining seconds of lockout, or 0 if not locked out
     */
    suspend fun getRemainingLockoutSeconds(): Long = getAttemptStatus().remainingLockoutSeconds
}

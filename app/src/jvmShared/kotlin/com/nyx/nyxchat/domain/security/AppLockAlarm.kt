package com.nyx.nyxchat.domain.security

/**
 * A wake-up at the app lock deadline, kept by the system rather than by the process.
 *
 * The deadline timer inside `AppLockObserver` is a coroutine in the process. A process the system
 * has frozen or put in deep sleep runs no coroutine, so the keys stay open in its memory past the
 * deadline until something else wakes it. This alarm is that something: the system starts or
 * unfreezes the process at the deadline and the lock runs ([AppLockAlarmHandler]).
 */
interface AppLockAlarm {
    /**
     * Arms the one alarm at [triggerAtElapsedMs] on `SystemClock.elapsedRealtime`, replacing an
     * earlier one. The system may deliver it late in Doze, never early.
     */
    fun arm(triggerAtElapsedMs: Long)

    /** Cancels the alarm, if one is armed. */
    fun cancel()
}

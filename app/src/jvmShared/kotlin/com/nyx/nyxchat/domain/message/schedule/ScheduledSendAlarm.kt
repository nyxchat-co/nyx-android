package com.nyx.nyxchat.domain.message.schedule

/**
 * The wake-up at the time of the next scheduled send, kept by the system rather than by the
 * process: a coroutine's delay stops in deep sleep. One alarm for the earliest time of all the
 * scheduled messages; when it goes off the due ones are sent ([SendDueScheduledMessagesUseCase]).
 *
 * It carries no message, chat or id, and it can send only while the app is unlocked: with no PIN
 * there are no keys, and what came due is sent at the next unlock.
 */
interface ScheduledSendAlarm {
    /**
     * Arms the one alarm at [atEpochMs], replacing an earlier one: exact where the platform allows
     * it, else the nearest time WorkManager can run a job at.
     */
    fun arm(atEpochMs: Long)

    /** Cancels the alarm, whichever way it was armed. */
    fun cancel()

    /**
     * Cancels the exact alarm only and never starts the fallback job's machinery, for the duress
     * erase, which has cancelled every scheduled job already (the fallback job is one) and must not
     * start WorkManager to do it again.
     */
    fun cancelExactAlarm()
}

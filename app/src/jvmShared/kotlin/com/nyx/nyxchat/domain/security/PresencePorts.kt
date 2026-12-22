package com.nyx.nyxchat.domain.security

/** Where the presence state lives. Readable before any unlock. */
interface PresenceStateStore {
    fun current(): PresenceState?

    /** [durable] writes before returning; false when the write to the disk failed. The value in memory has changed anyway, and the next save writes the whole state again. */
    fun save(state: PresenceState, durable: Boolean): Boolean
}

/** The three clocks, read now. */
interface PresenceClock {
    fun now(): PresenceNow
}

/** The system alarm that wakes the process for a look at the clocks. Inexact, allow-while-idle. */
interface PresenceAlarm {
    /** Arms the one alarm at [triggerAtElapsedMs] on the elapsed-realtime clock, replacing an earlier one. */
    fun arm(triggerAtElapsedMs: Long)

    fun cancel()
}

/** The reminder notification. Its text is fixed and says nothing but to unlock. */
interface PresenceReminder {
    fun post()

    fun cancel()
}

/** The crypto-erase of the key vault: needs no PIN and no unlock. */
interface VaultDestroyer {
    suspend fun destroy()
}

/** Locks an open session through the normal lock path; does nothing when none is open. */
interface SessionLock {
    fun lockNow()
}

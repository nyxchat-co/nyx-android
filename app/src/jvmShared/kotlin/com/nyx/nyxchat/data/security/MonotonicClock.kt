package com.nyx.nyxchat.data.security

/**
 * The clock the PIN lockout runs on: a time that the user's date and time settings cannot move,
 * and a count of the device's boots, which says when that time started over.
 */
interface MonotonicClock {
    /** Milliseconds since the device booted, deep sleep included. Starts over at every boot. */
    fun elapsedRealtimeMs(): Long

    /** How many times the device has booted, or [UNKNOWN_BOOT_COUNT] when the system does not say. */
    fun bootCount(): Int

    /** The wall clock, which the user can set: only the presence check reads it, as the witness of time the phone was off. */
    fun wallClockMs(): Long = System.currentTimeMillis()

    companion object {
        const val UNKNOWN_BOOT_COUNT = -1
    }
}

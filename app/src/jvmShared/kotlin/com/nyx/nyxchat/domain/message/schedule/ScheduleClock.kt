package com.nyx.nyxchat.domain.message.schedule

/**
 * The time scheduled sends are judged by: the device's wall clock, which the alarm's time is on
 * too. A seam for tests; `ScheduleModule` provides `System.currentTimeMillis`.
 */
fun interface ScheduleClock {
    fun now(): Long
}

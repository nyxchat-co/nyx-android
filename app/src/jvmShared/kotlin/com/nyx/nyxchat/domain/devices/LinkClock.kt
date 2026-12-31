package com.nyx.nyxchat.domain.devices

/** The time the limits of a link run on: it counts the hours the device slept, and the date and time settings do not move it. */
fun interface LinkClock {
    fun elapsedMs(): Long
}

package com.nyx.nyxchat.data.security

/** A [MonotonicClock] the test moves by hand; a reboot is [reboot]. */
class FakeMonotonicClock(
    var elapsedMs: Long = 1_000_000L,
    var boots: Int = 7,
    var wallMs: Long = 1_700_000_000_000L,
) : MonotonicClock {
    override fun elapsedRealtimeMs(): Long = elapsedMs

    override fun bootCount(): Int = boots

    override fun wallClockMs(): Long = wallMs

    fun advance(ms: Long) {
        elapsedMs += ms
    }

    /** A boot: the elapsed time starts over and the count goes up. */
    fun reboot(elapsedAfterBootMs: Long = 5_000L) {
        elapsedMs = elapsedAfterBootMs
        boots += 1
    }
}

package com.nyx.nyxchat.desktop.security

import com.nyx.nyxchat.data.security.MonotonicClock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DesktopMonotonicClockTest {
    @Test
    fun `elapsed time follows the source and the boot count is unknown`() {
        var sinceBoot = 5_000L
        val clock = DesktopMonotonicClock { sinceBoot }

        sinceBoot += 250

        assertEquals(5_250L, clock.elapsedRealtimeMs())
        assertEquals(MonotonicClock.UNKNOWN_BOOT_COUNT, clock.bootCount())
    }

    @Test
    fun `the system source counts up from boot`() {
        val clock = DesktopMonotonicClock()

        val first = clock.elapsedRealtimeMs()
        Thread.sleep(20)

        assertTrue(first > 0)
        assertTrue(clock.elapsedRealtimeMs() >= first + 15)
    }
}

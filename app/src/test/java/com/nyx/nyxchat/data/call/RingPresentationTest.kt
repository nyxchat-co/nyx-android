package com.nyx.nyxchat.data.call

import org.junit.Assert.assertEquals
import org.junit.Test

class RingPresentationTest {

    @Test
    fun `should open the call screen only for a new ring from a foreground or over the lock screen with no call screen up`() {
        val cases = listOf(
            // foreground, screenVisible, newRing, overLockScreen, expected
            listOf(true, false, true, false, true),
            listOf(false, false, true, false, false),
            listOf(true, true, true, false, false),
            // a loud ring on a locked or dark device that may draw over others opens it itself (ColorOS drops the full-screen intent)
            listOf(false, false, true, true, true),
            listOf(false, true, true, true, false),
            // a screen hidden while ringing (Home, screen-off, Back) restores the heads-up and never reopens
            listOf(true, false, false, false, false),
            listOf(false, false, false, false, false),
            listOf(false, true, false, false, false),
            listOf(false, false, false, true, false),
        )
        cases.forEach { (foreground, screenVisible, newRing, overLockScreen, expected) ->
            assertEquals(
                "foreground=$foreground screen=$screenVisible new=$newRing overLock=$overLockScreen",
                expected,
                opensCallScreen(foreground, screenVisible, newRing, overLockScreen),
            )
        }
    }

    @Test
    fun `should keep the notification quiet while the screen shows or its launch is within the timeout`() {
        val timeout = CallRinger.LAUNCH_TIMEOUT_MS
        val cases = listOf(
            // screenVisible, launchedAt, now, expected
            listOf(true, 0L, 10_000L, true),
            listOf(false, 0L, 10_000L, false),
            listOf(false, 10_000L, 10_000L + timeout - 1, true),
            listOf(false, 10_000L, 10_000L + timeout, false),
            listOf(true, 10_000L, 10_000L + timeout + 1, true),
        )
        cases.forEach { (screenVisible, launchedAt, now, expected) ->
            assertEquals("screen=$screenVisible launchedAt=$launchedAt now=$now", expected, ringQuiet(screenVisible as Boolean, launchedAt as Long, now as Long))
        }
    }
}

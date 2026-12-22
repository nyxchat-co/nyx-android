package com.nyx.nyxchat.domain.security

import com.nyx.nyxchat.constants.AppConstants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for [AppLockTimeout].
 *
 * The fallback behaviour is the security-relevant part. A persisted value this build does not
 * recognise — written by an older build, left behind by a shortened list, or planted in a
 * tampered preferences file — must never be read as "keep the session unlocked for longer".
 */
class AppLockTimeoutTest {

    @Test
    fun `should map each known millisecond value back to its rung`() {
        AppLockTimeout.entries.forEach { timeout ->
            assertEquals(timeout, AppLockTimeout.fromMillisOrDefault(timeout.millis))
        }
    }

    @Test
    fun `should fall back to one minute for an unrecognised value`() {
        // Given a value no rung matches, e.g. written by a build with a different list
        val unknown = 42_000L

        // Then
        assertEquals(AppLockTimeout.ONE_MINUTE, AppLockTimeout.fromMillisOrDefault(unknown))
    }

    @Test
    fun `should fall back to one minute rather than the longest rung for a tampered value`() {
        // Given a preferences file edited to claim a very long window
        val tampered = Long.MAX_VALUE

        // Then the fallback must not honour it — failing to the longest rung would let an
        // attacker with write access to preferences disable the app lock outright.
        val result = AppLockTimeout.fromMillisOrDefault(tampered)
        assertEquals(AppLockTimeout.ONE_MINUTE, result)
        assertTrue(result.millis < AppLockTimeout.FIFTEEN_MINUTES.millis)
    }

    @Test
    fun `should fall back to one minute for zero and negative values`() {
        assertEquals(AppLockTimeout.ONE_MINUTE, AppLockTimeout.fromMillisOrDefault(0L))
        assertEquals(AppLockTimeout.ONE_MINUTE, AppLockTimeout.fromMillisOrDefault(-1L))
    }

    @Test
    fun `should keep DEFAULT in step with the shipped constant`() {
        // The constant is what applies before the user ever opens Settings; if the two drift,
        // the Settings row shows a timeout the app is not actually enforcing.
        assertEquals(AppConstants.Security.APP_LOCK_TIMEOUT_MS, AppLockTimeout.DEFAULT.millis)
    }

    @Test
    fun `should list the rungs shortest to longest`() {
        // The picker renders entries in declaration order; unsorted rungs would read as a bug.
        val millis = AppLockTimeout.entries.map { it.millis }
        assertEquals(millis.sorted(), millis)
    }
}

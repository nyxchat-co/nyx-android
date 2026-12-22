package com.nyx.nyxchat.data.local.preferences

import com.nyx.nyxchat.data.security.PinAttemptManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The stored PIN attempts as [UserPreferences] loads them at start. [UserPreferences] builds its
 * EncryptedSharedPreferences itself, so the decode is tested on its own.
 */
class StoredPinAttemptInfoTest {
    @Test
    fun `keeps a record that holds only its total, so the ladder survives a relaunch`() {
        val info = storedPinAttemptInfo(
            failedAttempts = 0,
            lockoutEndElapsedMs = 0,
            lockoutDurationMs = 0,
            bootCount = 3,
            totalFailedAttempts = 5,
        )

        assertEquals(
            PinAttemptManager.AttemptInfo(
                failedAttempts = 0,
                totalFailedAttempts = 5,
                lockoutEndElapsedMs = 0,
                lockoutDurationMs = 0,
                bootCount = 3,
            ),
            info,
        )
    }

    @Test
    fun `keeps a record with failed attempts or a lockout`() {
        assertEquals(2, storedPinAttemptInfo(2, 0, 0, 1, 2)?.failedAttempts)
        val locked = storedPinAttemptInfo(0, 99, 60_000, 1, 5)
        assertEquals(99L, locked?.lockoutEndElapsedMs)
        assertEquals(60_000L, locked?.lockoutDurationMs)
    }

    @Test
    fun `reads no lockout from an end with no duration`() {
        // What an older install stored as a wall-clock end has no duration beside it
        assertNull(storedPinAttemptInfo(0, 1_700_000_000_000, 0, 0, 0))
    }

    @Test
    fun `reads nothing when no count is held`() {
        assertNull(storedPinAttemptInfo(0, 0, 0, 1, 0))
    }
}

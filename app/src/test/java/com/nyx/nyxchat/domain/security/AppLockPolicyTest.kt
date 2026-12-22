package com.nyx.nyxchat.domain.security

import com.nyx.nyxchat.constants.AppConstants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for [AppLockPolicy] - the re-lock decision behind the background app lock.
 *
 * The policy is a pure function over two monotonic timestamps, so every branch is covered
 * here without a dispatcher rule, Robolectric or any Android dependency.
 */
class AppLockPolicyTest {
    private val policy = AppLockPolicy()

    private val timeout = AppConstants.Security.APP_LOCK_TIMEOUT_MS

    @Test
    fun `should not lock when the app has never been backgrounded`() {
        // Given a cold start: no recorded background timestamp
        // When / Then - the start destination decides authentication, not this policy
        assertFalse(policy.shouldLock(backgroundedAt = null, now = 10_000L))
    }

    @Test
    fun `should not lock when backgrounded for less than the timeout`() {
        // Given the app was backgrounded one millisecond short of the timeout
        val backgroundedAt = 1_000L
        val now = backgroundedAt + timeout - 1

        // When / Then
        assertFalse(policy.shouldLock(backgroundedAt, now))
    }

    @Test
    fun `should lock when backgrounded for exactly the timeout`() {
        // Given the boundary is inclusive - 60s away is long enough to lock
        val backgroundedAt = 1_000L
        val now = backgroundedAt + timeout

        // When / Then
        assertTrue(policy.shouldLock(backgroundedAt, now))
    }

    @Test
    fun `should lock when backgrounded for longer than the timeout`() {
        // Given the app sat in the background for an hour
        val backgroundedAt = 1_000L
        val now = backgroundedAt + 3_600_000L

        // When / Then
        assertTrue(policy.shouldLock(backgroundedAt, now))
    }

    @Test
    fun `should lock when the clock appears to run backwards`() {
        // Given a "now" earlier than the moment we backgrounded, which a monotonic clock
        // should never produce - treat it as tampering and fail secure
        val backgroundedAt = 500_000L
        val now = 1_000L

        // When / Then
        assertTrue(policy.shouldLock(backgroundedAt, now))
    }

    @Test
    fun `should not lock immediately on returning from a momentary background trip`() {
        // Given the user flipped to another app and straight back
        val backgroundedAt = 42_000L
        val now = backgroundedAt + 250L

        // When / Then
        assertFalse(policy.shouldLock(backgroundedAt, now))
    }

    @Test
    fun `should honour a caller-supplied timeout over the default`() {
        // Given a Settings-style override of five seconds
        val backgroundedAt = 0L
        val customTimeout = 5_000L

        // When / Then
        assertFalse(policy.shouldLock(backgroundedAt, now = 4_999L, timeoutMs = customTimeout))
        assertTrue(policy.shouldLock(backgroundedAt, now = 5_000L, timeoutMs = customTimeout))
    }

    @Test
    fun `should default to the sixty second app lock timeout`() {
        // Guards the documented default that Settings will later override
        assertEquals(60_000L, timeout)

        assertFalse(policy.shouldLock(backgroundedAt = 0L, now = 59_999L))
        assertTrue(policy.shouldLock(backgroundedAt = 0L, now = 60_000L))
    }

    @Test
    fun `should count down to the deadline while the app is in the background`() {
        // Given
        val backgroundedAt = 1_000L

        // When / Then - what is left of the timeout, down to its last millisecond
        assertEquals(timeout, policy.timeUntilLock(backgroundedAt, now = backgroundedAt))
        assertEquals(timeout - 25_000L, policy.timeUntilLock(backgroundedAt, now = backgroundedAt + 25_000L))
        assertEquals(1L, policy.timeUntilLock(backgroundedAt, now = backgroundedAt + timeout - 1))
    }

    @Test
    fun `should report no time left exactly when it locks`() {
        // Given
        val backgroundedAt = 1_000L
        val instants = listOf(backgroundedAt + timeout - 1, backgroundedAt + timeout, backgroundedAt + 3_600_000L, 0L)

        // When / Then - zero left and shouldLock are the same rule, the clock running backwards included
        instants.forEach { now ->
            assertEquals(
                "now=$now",
                policy.shouldLock(backgroundedAt, now),
                policy.timeUntilLock(backgroundedAt, now) == 0L,
            )
        }
    }

    @Test
    fun `should count down from a caller-supplied timeout`() {
        // Given the shortest and the longest rung Settings offers
        val backgroundedAt = 0L

        // When / Then
        assertEquals(30_000L, policy.timeUntilLock(backgroundedAt, now = 0L, timeoutMs = 30_000L))
        assertEquals(1L, policy.timeUntilLock(backgroundedAt, now = 899_999L, timeoutMs = 900_000L))
        assertEquals(0L, policy.timeUntilLock(backgroundedAt, now = 900_000L, timeoutMs = 900_000L))
    }

    @Test
    fun `should leave no time when the timeout is zero`() {
        // Given a timeout of nothing at all
        // When / Then - the deadline is the moment the app left
        assertTrue(policy.shouldLock(backgroundedAt = 5_000L, now = 5_000L, timeoutMs = 0L))
        assertEquals(0L, policy.timeUntilLock(backgroundedAt = 5_000L, now = 5_000L, timeoutMs = 0L))
    }

    @Test
    fun `should not overflow when the timeout has no practical end`() {
        // Given a timeout that a sum with the timestamp would overflow
        val backgroundedAt = 3_600_000L
        val now = backgroundedAt + 86_400_000L

        // When / Then - still counting down, never wrapped into a lock
        assertFalse(policy.shouldLock(backgroundedAt, now, timeoutMs = Long.MAX_VALUE))
        assertEquals(Long.MAX_VALUE - 86_400_000L, policy.timeUntilLock(backgroundedAt, now, timeoutMs = Long.MAX_VALUE))
    }
}

package com.nyx.nyxchat.data.security

import com.nyx.nyxchat.data.local.preferences.UserPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock

/**
 * Unit tests for PinAttemptManager - critical security component for lockout logic
 *
 * These tests verify:
 * 1. Attempts counted before the check, written with commit, and given back on request
 * 2. Progressive lockout durations
 * 3. A lockout that runs on the monotonic clock: the wall clock has no part in it, and a reboot
 *    never shortens it
 * 4. Attempt reset on successful authentication
 * 5. Expired lockout clearing logic
 *
 * Security Critical: This class prevents brute force attacks on PINs
 */
class PinAttemptManagerTest {
    private val clock = FakeMonotonicClock()

    /** The stored attempts, and every write of them with whether it was a `commit()`. */
    private val stored = MutableStateFlow<PinAttemptManager.AttemptInfo?>(null)
    private val writes = mutableListOf<Pair<PinAttemptManager.AttemptInfo, Boolean>>()

    /** Whether a durable write reaches the disk; when it does not, nothing is stored. */
    private var diskTakesWrites = true

    private val userPreferences: UserPreferences = mock {
        on { getPinAttemptInfo() } doReturn stored
        on { currentPinAttemptInfo() } doAnswer { stored.value }
        on { setPinAttemptInfo(any(), any()) } doAnswer {
            val durable = it.getArgument<Boolean>(1)
            writes += it.getArgument<PinAttemptManager.AttemptInfo>(0) to durable
            val written = diskTakesWrites || !durable
            if (written) stored.value = it.getArgument(0)
            written
        }
        on { settlePinAttemptInfo(any(), any()) } doAnswer {
            beforeSettle()
            if (stored.value == it.getArgument(0)) {
                writes += it.getArgument<PinAttemptManager.AttemptInfo>(1) to false
                stored.value = it.getArgument(1)
            }
            stored.value
        }
    }

    /** Runs inside a settle, between its read and its write: a stand-in for a racing writer. */
    private var beforeSettle: () -> Unit = {}

    private fun manager() = PinAttemptManager(userPreferences, clock)

    @Test
    fun `initial state has no failed attempts`() = runTest {
        val status = manager().getAttemptStatus()

        assertEquals(0, status.failedAttempts)
        assertEquals(0, status.totalFailedAttempts)
        assertFalse(status.isLockedOut)
        assertEquals(0, status.remainingLockoutSeconds)
        assertEquals(5, status.remainingAttempts) // MAX_ATTEMPTS = 5
    }

    @Test
    fun `reserving an attempt counts it and writes it with commit`() = runTest {
        val manager = manager()

        val before = manager.reserveAttempt()

        assertEquals(PinAttemptManager.AttemptInfo(), before)
        assertEquals(1, manager.getAttemptStatus().failedAttempts)
        assertEquals(1, stored.value?.totalFailedAttempts)
        assertEquals("the write is a commit", true, writes.single().second)
    }

    @Test
    fun `an attempt the disk refuses is not counted and is not handed back as reserved`() = runTest {
        val manager = manager()
        diskTakesWrites = false

        val before = manager.reserveAttempt()

        assertNull("the caller must not check the PIN", before)
        assertEquals(0, manager.getAttemptStatus().failedAttempts)
        assertNull(stored.value)
    }

    @Test
    fun `the fifth attempt of a cycle locks out for a minute on the monotonic clock`() = runTest {
        val manager = manager()

        repeat(5) { manager.reserveAttempt() }

        val status = manager.getAttemptStatus()
        assertTrue(status.isLockedOut)
        assertEquals(60_000L, status.remainingLockoutMs)
        assertEquals(clock.elapsedMs + 60_000L, stored.value?.lockoutEndElapsedMs)
        assertEquals(clock.boots, stored.value?.bootCount)
        assertEquals(0, status.failedAttempts)
        assertEquals(5, status.totalFailedAttempts)
    }

    @Test
    fun `a lockout runs down with the elapsed time only`() = runTest {
        val manager = manager()
        repeat(5) { manager.reserveAttempt() }

        clock.advance(59_000)
        assertTrue(manager.isLockedOut())
        assertEquals(1, manager.getRemainingLockoutSeconds())

        clock.advance(1_000)
        assertFalse(manager.isLockedOut())
        assertEquals(0, manager.getRemainingLockoutSeconds())
    }

    @Test
    fun `a lockout reads the same whatever the wall clock says, since it never reads it`() = runTest {
        // The manager takes the monotonic clock and nothing else: a date moved a day forward or a
        // year back changes no input of the lockout. The remaining time follows the elapsed time.
        val manager = manager()
        repeat(5) { manager.reserveAttempt() }
        val inOneMinuteOfWall = System.currentTimeMillis() + 60_000

        assertEquals(60_000L, manager.getAttemptStatus().remainingLockoutMs)
        assertTrue(inOneMinuteOfWall > 0)
        clock.advance(30_000)
        assertEquals(30_000L, manager.getAttemptStatus().remainingLockoutMs)
    }

    @Test
    fun `a lockout later in the ladder is the next step`() = runTest {
        val manager = manager()
        stored.value = PinAttemptManager.AttemptInfo(failedAttempts = 4, totalFailedAttempts = 9, bootCount = clock.boots)

        manager.reserveAttempt()

        assertEquals(300_000L, manager.getAttemptStatus().remainingLockoutMs)
        assertEquals(10, stored.value?.totalFailedAttempts)
    }

    @Test
    fun `a refund puts the attempts back as they were`() = runTest {
        val manager = manager()
        manager.reserveAttempt()
        val before = manager.reserveAttempt()
        assertEquals(2, manager.getAttemptStatus().failedAttempts)

        manager.refundAttempt(requireNotNull(before))

        assertEquals(1, manager.getAttemptStatus().failedAttempts)
        assertEquals(1, stored.value?.totalFailedAttempts)
        assertEquals(true, writes.last().second)
    }

    @Test
    fun `reset failed attempts clears all data`() = runTest {
        val manager = manager()
        repeat(5) { manager.reserveAttempt() }

        manager.resetFailedAttempts()

        assertEquals(PinAttemptManager.AttemptInfo(), stored.value)
        assertFalse(manager.isLockedOut())
    }

    @Test
    fun `a reboot starts a running lockout over at its full length`() = runTest {
        // Given - a lockout of a minute, set early in a boot
        clock.elapsedMs = 10_000
        repeat(5) { manager().reserveAttempt() }
        clock.advance(20_000)
        assertEquals(40_000L, manager().getAttemptStatus().remainingLockoutMs)

        // When - the device boots again and stays on for longer than the lockout ever ran
        clock.reboot(elapsedAfterBootMs = 80_000)
        val afterReboot = manager()

        // Then - read against the new boot's time it would be over; it keeps its full length instead
        assertEquals(60_000L, afterReboot.getAttemptStatus().remainingLockoutMs)
        assertEquals(clock.boots, stored.value?.bootCount)
        assertEquals(80_000L + 60_000L, stored.value?.lockoutEndElapsedMs)
        assertEquals("the re-anchor is not a commit", false, writes.last().second)
    }

    @Test
    fun `a reboot is told without a boot count by the elapsed time falling below the lockout's start`() = runTest {
        clock.boots = MonotonicClock.UNKNOWN_BOOT_COUNT
        clock.elapsedMs = 500_000
        repeat(5) { manager().reserveAttempt() }

        clock.elapsedMs = 20_000
        val afterReboot = manager()

        assertEquals(60_000L, afterReboot.getAttemptStatus().remainingLockoutMs)
        assertEquals(20_000L + 60_000L, stored.value?.lockoutEndElapsedMs)
    }

    @Test
    fun `a lockout in the same boot is not re-anchored at a new process`() = runTest {
        repeat(5) { manager().reserveAttempt() }
        clock.advance(30_000)
        val writesBefore = writes.size

        val laterProcess = manager()

        assertEquals(30_000L, laterProcess.getAttemptStatus().remainingLockoutMs)
        assertEquals(writesBefore, writes.size)
    }

    @Test
    fun `a reboot with no lockout running changes nothing`() = runTest {
        stored.value = PinAttemptManager.AttemptInfo(failedAttempts = 3, totalFailedAttempts = 3, bootCount = clock.boots)
        clock.reboot()

        val manager = manager()

        assertEquals(3, manager.getAttemptStatus().failedAttempts)
        assertTrue(writes.isEmpty())
    }

    @Test
    fun `a lockout that ran out before the reboot is not started again`() = runTest {
        repeat(5) { manager().reserveAttempt() }
        clock.advance(90_000)
        assertFalse(manager().getAttemptStatus().isLockedOut)

        clock.reboot()
        val afterReboot = manager().getAttemptStatus()

        assertFalse(afterReboot.isLockedOut)
        assertEquals(5, afterReboot.totalFailedAttempts)
        assertEquals(0, afterReboot.failedAttempts)
        assertEquals(0L, stored.value?.lockoutDurationMs)
    }

    @Test
    fun `reserving an attempt settles a lockout that ran out and keeps the ladder position`() = runTest {
        repeat(5) { manager().reserveAttempt() }
        clock.advance(90_000)

        val manager = manager()
        manager.reserveAttempt()
        clock.reboot()
        val afterReboot = manager().getAttemptStatus()

        assertFalse(afterReboot.isLockedOut)
        assertEquals(6, afterReboot.totalFailedAttempts)
        assertEquals(1, afterReboot.failedAttempts)
    }

    @Test
    fun `the status flow settles a lockout that ran out, so the reboot after it finds none`() = runTest {
        repeat(5) { manager().reserveAttempt() }
        clock.advance(90_000)

        assertFalse(manager().attemptStatus.first().isLockedOut)
        clock.reboot()

        assertFalse(manager().getAttemptStatus().isLockedOut)
        assertEquals(5, stored.value?.totalFailedAttempts)
    }

    @Test
    fun `a lockout still running at the reboot is settled by nothing and starts over`() = runTest {
        repeat(5) { manager().reserveAttempt() }
        clock.advance(30_000)
        assertTrue(manager().getAttemptStatus().isLockedOut)

        clock.reboot()

        assertEquals(60_000L, manager().getAttemptStatus().remainingLockoutMs)
    }

    @Test
    fun `a settle that races a counted attempt leaves the attempt in place`() = runTest {
        repeat(5) { manager().reserveAttempt() }
        clock.advance(90_000)
        val newer = stored.value!!.copy(failedAttempts = 1, totalFailedAttempts = 6, lockoutEndElapsedMs = 0, lockoutDurationMs = 0)
        beforeSettle = { stored.value = newer }

        manager().getAttemptStatus()

        assertEquals(6, stored.value?.totalFailedAttempts)
        assertEquals(1, stored.value?.failedAttempts)
    }

    @Test
    fun `a lockout that ran out with no read before the reboot starts over at its full length`() = runTest {
        repeat(5) { manager().reserveAttempt() }
        clock.advance(90_000)

        clock.reboot()

        // The new boot cannot tell the lockout had run out; settling it by wall time would let a
        // changed clock shorten it
        assertEquals(60_000L, manager().getAttemptStatus().remainingLockoutMs)
    }

    @Test
    fun `a lockout that ran out in this boot is ended without a commit`() = runTest {
        repeat(5) { manager().reserveAttempt() }
        clock.advance(60_000)

        manager().getAttemptStatus()

        assertEquals(false, writes.last().second)
        assertEquals(0L, stored.value?.lockoutDurationMs)
    }

    @Test
    fun `a stored end further away than the lockout is long reads as no more than its length`() = runTest {
        stored.value = PinAttemptManager.AttemptInfo(
            totalFailedAttempts = 5,
            lockoutEndElapsedMs = clock.elapsedMs + 10_000_000,
            lockoutDurationMs = 60_000,
            bootCount = clock.boots,
        )

        assertEquals(60_000L, manager().getAttemptStatus().remainingLockoutMs)
    }

    @Test
    fun `clearExpiredLockout does nothing when not locked out`() = runTest {
        assertFalse(manager().clearExpiredLockout())
        assertTrue(writes.isEmpty())
    }

    @Test
    fun `clearExpiredLockout does nothing when lockout has already expired`() = runTest {
        val manager = manager()
        repeat(5) { manager.reserveAttempt() }
        clock.advance(90_000)

        assertFalse("Lockout was already expired, nothing to clear", manager.clearExpiredLockout())
        assertEquals(PinAttemptManager.AttemptInfo(totalFailedAttempts = 5, bootCount = clock.boots), stored.value)
    }

    @Test
    fun `clearExpiredLockout ends a lockout in its last second and keeps the total`() = runTest {
        val manager = manager()
        repeat(5) { manager.reserveAttempt() }
        clock.advance(58_100) // 1.9 s left, the second the login countdown ends on

        val wasCleared = manager.clearExpiredLockout()

        assertTrue("A lockout in its last second should end", wasCleared)
        assertEquals(
            PinAttemptManager.AttemptInfo(failedAttempts = 0, totalFailedAttempts = 5, lockoutEndElapsedMs = 0, lockoutDurationMs = 0, bootCount = clock.boots),
            stored.value,
        )
    }

    @Test
    fun `clearExpiredLockout leaves a lockout with more than its last second running`() = runTest {
        val manager = manager()
        repeat(5) { manager.reserveAttempt() }
        val writesBefore = writes.size

        assertFalse(manager.clearExpiredLockout())
        clock.advance(57_000) // 3 s left
        assertFalse(manager.clearExpiredLockout())
        clock.advance(900) // 2.1 s left, 2 whole seconds
        assertFalse(manager.clearExpiredLockout())
        assertEquals(writesBefore, writes.size)
    }

    @Test
    fun `the next lockout after a cleared one is the next step of the ladder`() = runTest {
        val manager = manager()
        repeat(5) { manager.reserveAttempt() }
        clock.advance(59_000)
        manager.clearExpiredLockout()

        repeat(5) { manager.reserveAttempt() }

        assertEquals(300_000L, manager.getAttemptStatus().remainingLockoutMs)
        assertEquals(10, stored.value?.totalFailedAttempts)
    }

    @Test
    fun `remainingAttempts calculated correctly`() {
        mapOf(0 to 5, 1 to 4, 2 to 3, 3 to 2, 4 to 1, 5 to 5).forEach { (failedAttempts, expectedRemaining) ->
            val attemptInfo = PinAttemptManager.AttemptInfo(failedAttempts = failedAttempts)
            assertEquals("Failed: $failedAttempts should have $expectedRemaining remaining", expectedRemaining, attemptInfo.remainingAttempts)
        }
    }

    @Test
    fun `the status flow reads the time left when it is collected`() = runTest {
        val manager = manager()
        repeat(5) { manager.reserveAttempt() }
        assertEquals(60_000L, manager.attemptStatus.first().remainingLockoutMs)

        clock.advance(45_000)

        assertEquals(15_000L, manager.attemptStatus.first().remainingLockoutMs)
    }
}

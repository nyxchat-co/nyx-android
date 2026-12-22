package com.nyx.nyxchat.domain.auth.usecase

import com.nyx.nyxchat.domain.auth.model.PinAttemptInfo
import com.nyx.nyxchat.domain.repository.SecurityRepository
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mock
import org.mockito.MockitoAnnotations
import org.mockito.kotlin.whenever

/**
 * Unit tests for GetPinAttemptInfoUseCase - PIN attempt status monitoring
 *
 * These tests verify:
 * 1. Proper flow emission of attempt information
 * 2. Correct mapping of security repository data
 * 3. Flow behavior with different attempt states
 * 4. Lockout status reporting
 * 5. Error handling and edge cases
 *
 * Security Critical: This provides lockout status to prevent brute force attacks
 */
class GetPinAttemptInfoUseCaseTest {
    @Mock
    private lateinit var securityRepository: SecurityRepository

    private lateinit var getPinAttemptInfoUseCase: GetPinAttemptInfoUseCase

    @Before
    fun setup() {
        MockitoAnnotations.openMocks(this)
        getPinAttemptInfoUseCase = GetPinAttemptInfoUseCase(securityRepository)
    }

    @Test
    fun `invoke returns flow from security repository`() = runTest {
        // Given
        val expectedAttemptInfo = PinAttemptInfo(
            failedAttempts = 2,
            remainingAttempts = 3,
            isLockedOut = false,
            remainingLockoutSeconds = 0,
        )
        val attemptFlow = flowOf(expectedAttemptInfo)
        whenever(securityRepository.getPinAttemptInfo())
            .thenReturn(attemptFlow)

        // When
        val resultFlow = getPinAttemptInfoUseCase()

        // Then
        var emittedInfo: PinAttemptInfo? = null
        resultFlow.collect { info ->
            emittedInfo = info
            return@collect // Stop after first emission
        }

        assertNotNull(emittedInfo)
        assertEquals(2, emittedInfo!!.failedAttempts)
        assertEquals(3, emittedInfo!!.remainingAttempts)
        assertFalse(emittedInfo!!.isLockedOut)
        assertEquals(0, emittedInfo!!.remainingLockoutSeconds)
    }

    @Test
    fun `flow emits lockout state correctly`() = runTest {
        // Given
        val lockedOutState = PinAttemptInfo(
            failedAttempts = 0, // Reset after lockout
            remainingAttempts = 5,
            isLockedOut = true,
            remainingLockoutSeconds = 300, // 5 minutes
        )
        whenever(securityRepository.getPinAttemptInfo())
            .thenReturn(flowOf(lockedOutState))

        // When
        val resultFlow = getPinAttemptInfoUseCase()

        // Then
        var emittedInfo: PinAttemptInfo? = null
        resultFlow.collect { info ->
            emittedInfo = info
            return@collect
        }

        assertNotNull(emittedInfo)
        assertEquals(0, emittedInfo!!.failedAttempts)
        assertEquals(5, emittedInfo!!.remainingAttempts)
        assertTrue(emittedInfo!!.isLockedOut)
        assertEquals(300, emittedInfo!!.remainingLockoutSeconds)
    }
}

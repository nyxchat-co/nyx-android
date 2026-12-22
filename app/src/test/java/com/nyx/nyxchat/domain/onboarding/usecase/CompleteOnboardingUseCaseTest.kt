package com.nyx.nyxchat.domain.onboarding.usecase

import com.nyx.nyxchat.domain.repository.OnboardingRepository
import com.nyx.nyxchat.domain.repository.UserRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mock
import org.mockito.MockitoAnnotations
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * Unit tests for CompleteOnboardingUseCase - critical setup flow completion
 *
 * These tests focus on BUSINESS LOGIC for setup completion:
 * 1. Successful data transfer from temporary → permanent storage
 * 2. Required field validation before completion
 * 3. Data persistence verification
 * 4. Temporary data cleanup after completion
 * 5. Error handling during critical setup completion
 */
class CompleteOnboardingUseCaseTest {
    @Mock
    private lateinit var onboardingRepository: OnboardingRepository

    @Mock
    private lateinit var userRepository: UserRepository

    private lateinit var completeOnboardingUseCase: CompleteOnboardingUseCase

    @Before
    fun setup() {
        MockitoAnnotations.openMocks(this)
        completeOnboardingUseCase = CompleteOnboardingUseCase(
            onboardingRepository = onboardingRepository,
            userRepository = userRepository,
        )
    }

    @Test
    fun `successful onboarding completion transfers all data correctly`() = runTest {
        // Given - User has completed all setup steps
        whenever(onboardingRepository.getDisplayName()).thenReturn("John Doe")
        whenever(onboardingRepository.getAvatar()).thenReturn("avatar_url_123")
        whenever(onboardingRepository.getPin()).thenReturn("123456")
        whenever(onboardingRepository.isBiometricsEnabled()).thenReturn(true)

        // When - User completes onboarding
        val result = completeOnboardingUseCase()

        // Then - All data should be transferred to permanent storage
        assertTrue("Onboarding should complete successfully", result is CompleteOnboardingUseCase.Result.Success)

        // Verify data transfer to permanent storage, then cleanup of temporary data
        val order = inOrder(userRepository, onboardingRepository)
        order.verify(userRepository).saveOnboardingProfile("John Doe", "avatar_url_123", true)
        order.verify(onboardingRepository).clearAll()
    }

    @Test
    fun `successful onboarding completion without avatar works correctly`() = runTest {
        // Given - User completed setup without setting avatar
        whenever(onboardingRepository.getDisplayName()).thenReturn("Jane Smith")
        whenever(onboardingRepository.getAvatar()).thenReturn(null) // No avatar
        whenever(onboardingRepository.getPin()).thenReturn("654321")
        whenever(onboardingRepository.isBiometricsEnabled()).thenReturn(false)

        // When - User completes onboarding
        val result = completeOnboardingUseCase()

        // Then - Should complete successfully even without avatar
        assertTrue("Onboarding should complete without avatar", result is CompleteOnboardingUseCase.Result.Success)

        // The absent avatar is passed through as null; the repository skips that write
        verify(userRepository).saveOnboardingProfile("Jane Smith", null, false)
        verify(onboardingRepository).clearAll()
    }

    @Test
    fun `missing display name prevents onboarding completion`() = runTest {
        // Given - User hasn't provided required display name
        whenever(onboardingRepository.getDisplayName()).thenReturn(null) // Missing!
        whenever(onboardingRepository.getAvatar()).thenReturn("avatar_url")
        whenever(onboardingRepository.getPin()).thenReturn("123456")
        whenever(onboardingRepository.isBiometricsEnabled()).thenReturn(true)

        // When - Attempting to complete onboarding
        val result = completeOnboardingUseCase()

        // Then - Should fail with clear error message
        assertTrue("Should fail when display name missing", result is CompleteOnboardingUseCase.Result.Error)
        assertEquals("Display name is required", (result as CompleteOnboardingUseCase.Result.Error).message)

        // Should not save any data or mark setup complete
        verify(userRepository, never()).saveOnboardingProfile(any(), anyOrNull(), any())
        verify(onboardingRepository, never()).clearAll()
    }

    @Test
    fun `empty display name prevents onboarding completion`() = runTest {
        // Given - User provided empty display name
        whenever(onboardingRepository.getDisplayName()).thenReturn("   ") // Empty/whitespace
        whenever(onboardingRepository.getPin()).thenReturn("123456")
        whenever(onboardingRepository.isBiometricsEnabled()).thenReturn(false) // Add missing mock

        // When - Attempting to complete onboarding
        val result = completeOnboardingUseCase()

        // Then - Should fail with validation error
        assertTrue("Should fail for empty display name", result is CompleteOnboardingUseCase.Result.Error)
        assertEquals("Display name is required", (result as CompleteOnboardingUseCase.Result.Error).message)
    }

    @Test
    fun `missing PIN prevents onboarding completion`() = runTest {
        // Given - User hasn't set up PIN (critical security step)
        whenever(onboardingRepository.getDisplayName()).thenReturn("John Doe")
        whenever(onboardingRepository.getPin()).thenReturn(null) // Missing PIN!
        whenever(onboardingRepository.isBiometricsEnabled()).thenReturn(false)

        // When - Attempting to complete onboarding
        val result = completeOnboardingUseCase()

        // Then - Should fail with security error
        assertTrue("Should fail when PIN missing", result is CompleteOnboardingUseCase.Result.Error)
        assertEquals("PIN is required", (result as CompleteOnboardingUseCase.Result.Error).message)

        // Should not compromise security by completing without PIN
        verify(userRepository, never()).saveOnboardingProfile(any(), anyOrNull(), any())
        verify(onboardingRepository, never()).clearAll()
    }

    @Test
    fun `empty PIN prevents onboarding completion`() = runTest {
        // Given - User provided empty PIN
        whenever(onboardingRepository.getDisplayName()).thenReturn("John Doe")
        whenever(onboardingRepository.getPin()).thenReturn("") // Empty PIN
        whenever(onboardingRepository.isBiometricsEnabled()).thenReturn(true)

        // When - Attempting to complete onboarding
        val result = completeOnboardingUseCase()

        // Then - Should fail with security validation
        assertTrue("Should fail for empty PIN", result is CompleteOnboardingUseCase.Result.Error)
        assertEquals("PIN is required", (result as CompleteOnboardingUseCase.Result.Error).message)
    }

    @Test
    fun `storage error during data transfer is handled gracefully`() = runTest {
        // Given - Valid setup data but storage fails
        whenever(onboardingRepository.getDisplayName()).thenReturn("John Doe")
        whenever(onboardingRepository.getPin()).thenReturn("123456")
        whenever(onboardingRepository.isBiometricsEnabled()).thenReturn(false)

        // Storage fails during critical operation
        doThrow(RuntimeException("Storage system unavailable"))
            .whenever(userRepository)
            .saveOnboardingProfile(eq("John Doe"), anyOrNull(), eq(false))

        // When - Attempting to complete onboarding
        val result = completeOnboardingUseCase()

        // Then - Should report storage error to user
        assertTrue("Should handle storage errors", result is CompleteOnboardingUseCase.Result.Error)
        assertEquals("Storage system unavailable", (result as CompleteOnboardingUseCase.Result.Error).message)

        // Temporary data stays in place so the user can retry
        verify(onboardingRepository, never()).clearAll()
    }

    @Test
    fun `cleanup error during completion is handled gracefully`() = runTest {
        // Given - Valid setup data, successful save, but cleanup fails
        whenever(onboardingRepository.getDisplayName()).thenReturn("John Doe")
        whenever(onboardingRepository.getPin()).thenReturn("123456")
        whenever(onboardingRepository.isBiometricsEnabled()).thenReturn(false)

        // Cleanup fails after successful data transfer
        whenever(onboardingRepository.clearAll())
            .thenThrow(RuntimeException("Cleanup failed"))

        // When - Completing onboarding
        val result = completeOnboardingUseCase()

        // Then - Should report cleanup error
        assertTrue("Should handle cleanup errors", result is CompleteOnboardingUseCase.Result.Error)
        assertEquals("Cleanup failed", (result as CompleteOnboardingUseCase.Result.Error).message)
    }

    @Test
    fun `network error during completion provides helpful message`() = runTest {
        // Given - Network failure during critical operation
        whenever(onboardingRepository.getDisplayName()).thenReturn("John Doe")
        whenever(onboardingRepository.getPin()).thenReturn("123456")
        whenever(onboardingRepository.isBiometricsEnabled()).thenReturn(true)

        doThrow(RuntimeException()) // No message
            .whenever(userRepository)
            .saveOnboardingProfile(any(), anyOrNull(), any())

        // When - Network fails during completion
        val result = completeOnboardingUseCase()

        // Then - Should provide fallback error message
        assertTrue("Should handle network errors", result is CompleteOnboardingUseCase.Result.Error)
        assertEquals("Failed to complete onboarding", (result as CompleteOnboardingUseCase.Result.Error).message)
    }

    @Test
    fun `should rethrow cancellation from saveOnboardingProfile`() = runTest {
        // Given - valid setup data, and the caller's scope is cancelled while the profile write runs
        whenever(onboardingRepository.getDisplayName()).thenReturn("John Doe")
        whenever(onboardingRepository.getPin()).thenReturn("123456")
        whenever(onboardingRepository.isBiometricsEnabled()).thenReturn(false)
        whenever(userRepository.saveOnboardingProfile(any(), anyOrNull(), any()))
            .doSuspendableAnswer { throw CancellationException("x") }

        // When / Then - the cancellation propagates, so the caller stops instead of reporting a failure
        val thrown = assertThrows(CancellationException::class.java) {
            runBlocking { completeOnboardingUseCase() }
        }
        assertEquals("x", thrown.message)

        // Temporary data stays in place so the next attempt can complete onboarding
        verify(onboardingRepository, never()).clearAll()
    }

    @Test
    fun `biometrics disabled state is preserved correctly`() = runTest {
        // Given - User chose to disable biometrics during setup
        whenever(onboardingRepository.getDisplayName()).thenReturn("Privacy User")
        whenever(onboardingRepository.getPin()).thenReturn("999999")
        whenever(onboardingRepository.isBiometricsEnabled()).thenReturn(false) // Explicitly disabled
        whenever(onboardingRepository.getAvatar()).thenReturn(null)

        // When - Completing onboarding
        val result = completeOnboardingUseCase()

        // Then - Should respect user's biometric choice
        assertTrue("Should complete with biometrics disabled", result is CompleteOnboardingUseCase.Result.Success)
        verify(userRepository).saveOnboardingProfile("Privacy User", null, false)
    }

    @Test
    fun `all required validation steps are performed in correct order`() = runTest {
        // Given - Invalid data in multiple fields
        whenever(onboardingRepository.getDisplayName()).thenReturn("") // Invalid first
        whenever(onboardingRepository.getPin()).thenReturn("") // Invalid second
        whenever(onboardingRepository.isBiometricsEnabled()).thenReturn(false) // Add missing mock

        // When - Attempting completion
        val result = completeOnboardingUseCase()

        // Then - Should fail on FIRST validation error (display name)
        assertTrue("Should fail validation", result is CompleteOnboardingUseCase.Result.Error)
        assertEquals("Display name is required", (result as CompleteOnboardingUseCase.Result.Error).message)

        // Should not proceed to PIN validation or any storage operations
        verify(userRepository, never()).saveOnboardingProfile(any(), anyOrNull(), any())
    }
}

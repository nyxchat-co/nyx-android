package com.nyx.nyxchat.domain.auth.usecase

import com.nyx.nyxchat.domain.repository.OnboardingRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mock
import org.mockito.MockitoAnnotations
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * Unit tests for EnableBiometricsUseCase - biometric setup during onboarding
 *
 * These tests verify:
 * 1. Successfully enabling biometrics
 * 2. Successfully disabling biometrics
 * 3. Repository error handling
 * 4. Exception propagation and error messages
 *
 * Security Critical: Biometrics provide additional security layer
 */
class EnableBiometricsUseCaseTest {
    @Mock
    private lateinit var onboardingRepository: OnboardingRepository

    private lateinit var enableBiometricsUseCase: EnableBiometricsUseCase

    @Before
    fun setup() {
        MockitoAnnotations.openMocks(this)
        enableBiometricsUseCase = EnableBiometricsUseCase(onboardingRepository)
    }

    @Test
    fun `enabling biometrics returns Success`() = runTest {
        // Given
        val params = EnableBiometricsUseCase.Params(enableBiometrics = true)

        // When
        val result = enableBiometricsUseCase(params)

        // Then
        assertTrue(result is EnableBiometricsUseCase.Result.Success)
        verify(onboardingRepository).setBiometricsEnabled(true)
    }

    @Test
    fun `disabling biometrics returns Success`() = runTest {
        // Given
        val params = EnableBiometricsUseCase.Params(enableBiometrics = false)

        // When
        val result = enableBiometricsUseCase(params)

        // Then
        assertTrue(result is EnableBiometricsUseCase.Result.Success)
        verify(onboardingRepository).setBiometricsEnabled(false)
    }

    @Test
    fun `repository exception returns Error with message`() = runTest {
        // Given
        val params = EnableBiometricsUseCase.Params(enableBiometrics = true)
        whenever(onboardingRepository.setBiometricsEnabled(true))
            .thenThrow(RuntimeException("Database error"))

        // When
        val result = enableBiometricsUseCase(params)

        // Then
        assertTrue(result is EnableBiometricsUseCase.Result.Error)
        assertEquals("Database error", (result as EnableBiometricsUseCase.Result.Error).message)
    }

    @Test
    fun `repository exception without message returns default error`() = runTest {
        // Given
        val params = EnableBiometricsUseCase.Params(enableBiometrics = false)
        whenever(onboardingRepository.setBiometricsEnabled(false))
            .thenThrow(RuntimeException())

        // When
        val result = enableBiometricsUseCase(params)

        // Then
        assertTrue(result is EnableBiometricsUseCase.Result.Error)
        assertEquals(
            "Failed to update biometrics preference",
            (result as EnableBiometricsUseCase.Result.Error).message,
        )
    }
}

package com.nyx.nyxchat.domain.auth.usecase

import com.nyx.nyxchat.domain.model.AuthenticationResult
import com.nyx.nyxchat.domain.model.FailureReason
import com.nyx.nyxchat.domain.repository.SecurityRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mock
import org.mockito.Mockito.verify
import org.mockito.MockitoAnnotations
import org.mockito.kotlin.whenever

/**
 * Unit tests for ValidatePinUseCase - critical PIN validation during authentication
 *
 * These tests verify:
 * 1. Successful PIN validation returns Success
 * 2. Invalid PIN returns InvalidPin result
 * 3. Lockout scenarios are properly handled
 * 4. Different failure reasons are mapped correctly
 * 5. Exception handling and error mapping
 * 6. Input validation and edge cases
 *
 * Security Critical: This use case is the primary authentication gate
 */
class ValidatePinUseCaseTest {
    @Mock
    private lateinit var securityRepository: SecurityRepository

    private lateinit var validatePinUseCase: ValidatePinUseCase

    @Before
    fun setup() {
        MockitoAnnotations.openMocks(this)
        validatePinUseCase = ValidatePinUseCase(securityRepository)
    }

    @Test
    fun `successful PIN validation returns Success`() = runTest {
        // Given
        val validPin = "123456"
        val params = ValidatePinUseCase.Params(validPin)
        whenever(securityRepository.verifyPin(validPin))
            .thenReturn(AuthenticationResult.Success)

        // When
        val result = validatePinUseCase(params)

        // Then
        assertTrue(result is ValidatePinUseCase.Result.Success)
        verify(securityRepository).verifyPin(validPin)
    }

    @Test
    fun `invalid PIN returns InvalidPin result`() = runTest {
        // Given
        val invalidPin = "999999"
        val params = ValidatePinUseCase.Params(invalidPin)
        whenever(securityRepository.verifyPin(invalidPin))
            .thenReturn(AuthenticationResult.Failure(FailureReason.INVALID_CREDENTIALS))

        // When
        val result = validatePinUseCase(params)

        // Then
        assertTrue(result is ValidatePinUseCase.Result.InvalidPin)
        verify(securityRepository).verifyPin(invalidPin)
    }

    @Test
    fun `locked out app returns LockedOut with remaining seconds`() = runTest {
        // Given
        val pin = "123456"
        val remainingSeconds = 300L // 5 minutes
        val params = ValidatePinUseCase.Params(pin)
        whenever(securityRepository.verifyPin(pin))
            .thenReturn(AuthenticationResult.LockedOut(remainingSeconds))

        // When
        val result = validatePinUseCase(params)

        // Then
        assertTrue(result is ValidatePinUseCase.Result.LockedOut)
        assertEquals(remainingSeconds, (result as ValidatePinUseCase.Result.LockedOut).remainingSeconds)
        verify(securityRepository).verifyPin(pin)
    }

    @Test
    fun `repository exception returns validation error`() = runTest {
        // Given
        val pin = "123456"
        val params = ValidatePinUseCase.Params(pin)
        whenever(securityRepository.verifyPin(pin))
            .thenThrow(RuntimeException("Repository error"))

        // When
        val result = validatePinUseCase(params)

        // Then
        assertTrue(result is ValidatePinUseCase.Result.Error)
        assertEquals(
            ValidatePinUseCase.Result.ErrorType.VALIDATION_ERROR,
            (result as ValidatePinUseCase.Result.Error).errorType,
        )
    }

    @Test
    fun `every failure reason but a wrong PIN or a locked keystore is an authentication failed error`() = runTest {
        FailureReason.entries.filter { it != FailureReason.INVALID_CREDENTIALS && it != FailureReason.DEVICE_UNLOCK_NEEDED }.forEach { reason ->
            whenever(securityRepository.verifyPin("123456")).thenReturn(AuthenticationResult.Failure(reason))

            val result = validatePinUseCase(ValidatePinUseCase.Params("123456"))

            val error = result as? ValidatePinUseCase.Result.Error
            assertEquals(reason.name, ValidatePinUseCase.Result.ErrorType.AUTHENTICATION_FAILED, error?.errorType)
        }
    }

    @Test
    fun `a locked keystore is a device unlock needed error`() = runTest {
        whenever(securityRepository.verifyPin("123456"))
            .thenReturn(AuthenticationResult.Failure(FailureReason.DEVICE_UNLOCK_NEEDED))

        val result = validatePinUseCase(ValidatePinUseCase.Params("123456"))

        assertEquals(
            ValidatePinUseCase.Result.ErrorType.DEVICE_UNLOCK_NEEDED,
            (result as? ValidatePinUseCase.Result.Error)?.errorType,
        )
    }

    @Test
    fun `an empty, very long or symbol PIN reaches the repository as typed`() = runTest {
        listOf("", "1234567890123456789012345678901234567890", "!@#\$%^").forEach { pin ->
            whenever(securityRepository.verifyPin(pin))
                .thenReturn(AuthenticationResult.Failure(FailureReason.INVALID_CREDENTIALS))

            assertTrue(pin, validatePinUseCase(ValidatePinUseCase.Params(pin)) is ValidatePinUseCase.Result.InvalidPin)
            verify(securityRepository).verifyPin(pin)
        }
    }
}

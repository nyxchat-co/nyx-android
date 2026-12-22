package com.nyx.nyxchat.domain.qr.usecase

import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.repository.QrScanRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.mockito.Mock
import org.mockito.MockitoAnnotations
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * Unit tests for ValidateConnectionCodeUseCase
 * Tests business logic for QR connection code validation
 */
class ValidateConnectionCodeUseCaseTest {

    @Mock
    private lateinit var qrScanRepository: QrScanRepository

    private lateinit var useCase: ValidateConnectionCodeUseCase

    @Before
    fun setUp() {
        MockitoAnnotations.openMocks(this)
        useCase = ValidateConnectionCodeUseCase(qrScanRepository)
    }

    @Test
    fun `execute returns success when code is valid`() = runTest {
        // Given - Repository validates code as valid
        val validCode = "valid_connection_code_12345"
        whenever(qrScanRepository.validateConnectionCode(validCode))
            .thenReturn(Result.Success(true))

        // When - Execute use case
        val result = useCase(validCode)

        // Then - Should return success with valid result
        assertTrue("Should return success", result is ValidateConnectionCodeUseCase.Result.Success)
        val successResult = result as ValidateConnectionCodeUseCase.Result.Success
        assertTrue("Should return valid code", successResult.isValid)
        verify(qrScanRepository).validateConnectionCode(validCode)
    }

    @Test
    fun `execute returns success when code is invalid`() = runTest {
        // Given - Repository validates code as invalid
        val invalidCode = "invalid"
        whenever(qrScanRepository.validateConnectionCode(invalidCode))
            .thenReturn(Result.Success(false))

        // When - Execute use case
        val result = useCase(invalidCode)

        // Then - Should return success with invalid result
        assertTrue("Should return success", result is ValidateConnectionCodeUseCase.Result.Success)
        val successResult = result as ValidateConnectionCodeUseCase.Result.Success
        assertFalse("Should return invalid code", successResult.isValid)
        verify(qrScanRepository).validateConnectionCode(invalidCode)
    }

    @Test
    fun `execute returns error when repository returns error`() = runTest {
        // Given - Repository returns error
        val code = "test_code"
        val expectedException = AppError.NetworkError("Validation failed")
        whenever(qrScanRepository.validateConnectionCode(code))
            .thenReturn(Result.Error(expectedException))

        // When - Execute use case
        val result = useCase(code)

        // Then - Should return error with exception
        assertTrue("Should return error", result is ValidateConnectionCodeUseCase.Result.Error)
        val errorResult = result as ValidateConnectionCodeUseCase.Result.Error
        assertTrue("Should have error type", errorResult.errorType == ValidateConnectionCodeUseCase.Result.ErrorType.VALIDATION_FAILED)
        verify(qrScanRepository).validateConnectionCode(code)
    }

    @Test
    fun `execute returns error when repository throws exception`() = runTest {
        // Given - Repository throws exception
        val code = "test_code"
        val expectedException = RuntimeException("Network error")
        whenever(qrScanRepository.validateConnectionCode(code))
            .thenThrow(expectedException)

        // When - Execute use case
        val result = useCase(code)

        // Then - Should return error with exception
        assertTrue("Should return error", result is ValidateConnectionCodeUseCase.Result.Error)
        val errorResult = result as ValidateConnectionCodeUseCase.Result.Error
        assertTrue("Should have error type", errorResult.errorType == ValidateConnectionCodeUseCase.Result.ErrorType.UNKNOWN_ERROR)
        verify(qrScanRepository).validateConnectionCode(code)
    }

    @Test
    fun `invoke rethrows a cancellation instead of reporting an error`() = runTest {
        // Given - the caller's coroutine is cancelled while the repository runs
        val cancellation = CancellationException("screen left")
        whenever(qrScanRepository.validateConnectionCode("test_code")).thenThrow(cancellation)

        // When - Then - the cancellation keeps unwinding, it is not mapped to an error result
        try {
            useCase("test_code")
            fail("Expected the cancellation to be rethrown")
        } catch (e: CancellationException) {
            assertSame(cancellation, e)
        }
    }
}

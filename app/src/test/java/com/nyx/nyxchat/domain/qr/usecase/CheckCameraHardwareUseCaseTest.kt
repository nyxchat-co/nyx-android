package com.nyx.nyxchat.domain.qr.usecase

import com.nyx.nyxchat.domain.repository.QrScanRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.mockito.Mock
import org.mockito.MockitoAnnotations
import org.mockito.kotlin.whenever

class CheckCameraHardwareUseCaseTest {

    @Mock
    private lateinit var qrScanRepository: QrScanRepository

    private lateinit var checkCameraHardwareUseCase: CheckCameraHardwareUseCase

    @Before
    fun setup() {
        MockitoAnnotations.openMocks(this)
        checkCameraHardwareUseCase = CheckCameraHardwareUseCase(qrScanRepository)
    }

    @Test
    fun `invoke returns Success with true when device has camera hardware`() = runTest {
        // Given
        whenever(qrScanRepository.hasCameraHardware()).thenReturn(true)

        // When
        val result = checkCameraHardwareUseCase(Unit)

        // Then
        assertTrue("Should succeed", result is CheckCameraHardwareUseCase.Result.Success)
        val successResult = result as CheckCameraHardwareUseCase.Result.Success
        assertTrue("Should have camera hardware", successResult.hasCameraHardware)
    }

    @Test
    fun `invoke returns Success with false when device has no camera hardware`() = runTest {
        // Given
        whenever(qrScanRepository.hasCameraHardware()).thenReturn(false)

        // When
        val result = checkCameraHardwareUseCase(Unit)

        // Then
        assertTrue("Should succeed", result is CheckCameraHardwareUseCase.Result.Success)
        val successResult = result as CheckCameraHardwareUseCase.Result.Success
        assertFalse("Should not have camera hardware", successResult.hasCameraHardware)
    }

    @Test
    fun `invoke returns Error when repository throws exception`() = runTest {
        // Given
        whenever(qrScanRepository.hasCameraHardware()).thenThrow(RuntimeException("Hardware check failed"))

        // When
        val result = checkCameraHardwareUseCase(Unit)

        // Then
        assertTrue("Should fail", result is CheckCameraHardwareUseCase.Result.Error)
        val errorResult = result as CheckCameraHardwareUseCase.Result.Error
        assertEquals(
            "Should have hardware check failed error",
            CheckCameraHardwareUseCase.Result.ErrorType.HARDWARE_CHECK_FAILED,
            errorResult.errorType,
        )
    }

    @Test
    fun `invoke rethrows a cancellation instead of reporting an error`() = runTest {
        // Given - the caller's coroutine is cancelled while the repository runs
        val cancellation = CancellationException("screen left")
        whenever(qrScanRepository.hasCameraHardware()).thenThrow(cancellation)

        // When - Then - the cancellation keeps unwinding, it is not mapped to an error result
        try {
            checkCameraHardwareUseCase(Unit)
            fail("Expected the cancellation to be rethrown")
        } catch (e: CancellationException) {
            assertSame(cancellation, e)
        }
    }
}

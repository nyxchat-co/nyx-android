package com.nyx.nyxchat.domain.qr.usecase

import com.nyx.nyxchat.domain.model.CameraPermissionState
import com.nyx.nyxchat.domain.repository.QrScanRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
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
 * Unit tests for GetCameraPermissionStateUseCase
 * Tests business logic for camera permission state retrieval
 */
class GetCameraPermissionStateUseCaseTest {

    @Mock
    private lateinit var qrScanRepository: QrScanRepository

    private lateinit var useCase: GetCameraPermissionStateUseCase

    @Before
    fun setUp() {
        MockitoAnnotations.openMocks(this)
        useCase = GetCameraPermissionStateUseCase(qrScanRepository)
    }

    @Test
    fun `execute returns error when repository throws exception`() = runTest {
        // Given - Repository throws exception
        val expectedException = RuntimeException("Permission check failed")
        whenever(qrScanRepository.getCameraPermissionState()).thenThrow(expectedException)

        // When - Execute use case
        val result = useCase(Unit)

        // Then - Should return error with exception
        assertTrue("Should return error", result is GetCameraPermissionStateUseCase.Result.Error)
        val errorResult = result as GetCameraPermissionStateUseCase.Result.Error
        assertTrue("Should have error type", errorResult.errorType == GetCameraPermissionStateUseCase.Result.ErrorType.PERMISSION_CHECK_FAILED)
        verify(qrScanRepository).getCameraPermissionState()
    }

    @Test
    fun `invoke rethrows a cancellation instead of reporting an error`() = runTest {
        // Given - the caller's coroutine is cancelled while the repository runs
        val cancellation = CancellationException("screen left")
        whenever(qrScanRepository.getCameraPermissionState()).thenThrow(cancellation)

        // When - Then - the cancellation keeps unwinding, it is not mapped to an error result
        try {
            useCase(Unit)
            fail("Expected the cancellation to be rethrown")
        } catch (e: CancellationException) {
            assertSame(cancellation, e)
        }
    }

    @Test
    fun `execute returns the repository's permission state whatever it is`() = runTest {
        CameraPermissionState.entries.forEach { state ->
            whenever(qrScanRepository.getCameraPermissionState()).thenReturn(state)

            val result = useCase(Unit)

            assertEquals(state, (result as GetCameraPermissionStateUseCase.Result.Success).permissionState)
        }
    }
}

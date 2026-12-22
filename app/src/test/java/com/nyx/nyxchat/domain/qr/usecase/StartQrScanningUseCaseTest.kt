package com.nyx.nyxchat.domain.qr.usecase

import com.nyx.nyxchat.domain.model.QrScanResult
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.repository.QrScanRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.mockito.Mock
import org.mockito.MockitoAnnotations
import org.mockito.kotlin.whenever

/**
 * Unit tests for StartQrScanningUseCase
 */
class StartQrScanningUseCaseTest {

    @Mock
    private lateinit var qrScanRepository: QrScanRepository

    private lateinit var useCase: StartQrScanningUseCase

    @Before
    fun setUp() {
        MockitoAnnotations.openMocks(this)
        useCase = StartQrScanningUseCase(qrScanRepository)
    }

    @Test
    fun `invoke returns the scan results flow`() = runTest {
        // Given
        val flow: Flow<Result<QrScanResult>> = emptyFlow()
        whenever(qrScanRepository.startScanning()).thenReturn(flow)

        // When
        val result = useCase(Unit)

        // Then
        assertTrue("Should return success", result is StartQrScanningUseCase.Result.Success)
        assertSame(flow, (result as StartQrScanningUseCase.Result.Success).scanResults)
    }

    @Test
    fun `invoke returns an error when the repository throws`() = runTest {
        // Given
        whenever(qrScanRepository.startScanning()).thenThrow(IllegalStateException("camera busy"))

        // When
        val result = useCase(Unit)

        // Then
        assertTrue("Should return error", result is StartQrScanningUseCase.Result.Error)
        assertTrue(
            (result as StartQrScanningUseCase.Result.Error).errorType ==
                StartQrScanningUseCase.Result.ErrorType.SCANNING_FAILED,
        )
    }

    @Test
    fun `invoke rethrows a cancellation instead of reporting an error`() = runTest {
        // Given - the caller's coroutine is cancelled while the repository runs
        val cancellation = CancellationException("screen left")
        whenever(qrScanRepository.startScanning()).thenThrow(cancellation)

        // When - Then - the cancellation keeps unwinding, it is not mapped to an error result
        try {
            useCase(Unit)
            fail("Expected the cancellation to be rethrown")
        } catch (e: CancellationException) {
            assertSame(cancellation, e)
        }
    }
}

package com.nyx.nyxchat.domain.qr.usecase

import com.nyx.nyxchat.domain.UseCase
import com.nyx.nyxchat.domain.model.QrScanResult
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.repository.QrScanRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject

/**
 * Use case to start QR code scanning
 * Returns a flow of scan results that can be observed by the UI layer
 */
class StartQrScanningUseCase @Inject constructor(
    private val qrScanRepository: QrScanRepository,
) : UseCase<Unit, StartQrScanningUseCase.Result> {

    sealed class Result {
        data class Success(val scanResults: Flow<com.nyx.nyxchat.domain.model.Result<QrScanResult>>) : Result()
        data class Error(val errorType: ErrorType) : Result()

        enum class ErrorType {
            CAMERA_ACCESS_FAILED,
            SCANNING_FAILED,
            UNKNOWN_ERROR,
        }
    }

    override suspend fun invoke(params: Unit): Result = try {
        val scanResults = qrScanRepository.startScanning()
        Result.Success(scanResults)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.Error(Result.ErrorType.SCANNING_FAILED)
    }
}

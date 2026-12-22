package com.nyx.nyxchat.domain.qr.usecase

import com.nyx.nyxchat.domain.UseCase
import com.nyx.nyxchat.domain.repository.QrScanRepository
import javax.inject.Inject

/**
 * Use case to stop QR code scanning and release camera resources
 */
class StopQrScanningUseCase @Inject constructor(
    private val qrScanRepository: QrScanRepository,
) : UseCase<Unit, StopQrScanningUseCase.Result> {

    sealed class Result {
        object Success : Result()
        data class Error(val errorType: ErrorType) : Result()

        enum class ErrorType {
            STOP_SCANNING_FAILED,
            UNKNOWN_ERROR,
        }
    }

    override suspend fun invoke(params: Unit): Result = try {
        qrScanRepository.stopScanning()
        Result.Success
    } catch (e: Exception) {
        Result.Error(Result.ErrorType.STOP_SCANNING_FAILED)
    }
}

package com.nyx.nyxchat.domain.qr.usecase

import com.nyx.nyxchat.domain.UseCase
import com.nyx.nyxchat.domain.repository.QrScanRepository
import kotlinx.coroutines.CancellationException
import javax.inject.Inject

/**
 * Use case to check if the device has camera hardware available.
 * This is essential for Chrome OS compatibility and devices without cameras.
 */
class CheckCameraHardwareUseCase @Inject constructor(
    private val qrScanRepository: QrScanRepository,
) : UseCase<Unit, CheckCameraHardwareUseCase.Result> {

    sealed class Result {
        data class Success(val hasCameraHardware: Boolean) : Result()
        data class Error(val errorType: ErrorType) : Result()

        enum class ErrorType {
            HARDWARE_CHECK_FAILED,
            UNKNOWN_ERROR,
        }
    }

    override suspend fun invoke(params: Unit): Result = try {
        val hasCameraHardware = qrScanRepository.hasCameraHardware()
        Result.Success(hasCameraHardware)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.Error(Result.ErrorType.HARDWARE_CHECK_FAILED)
    }
}

package com.nyx.nyxchat.domain.qr.usecase

import com.nyx.nyxchat.domain.UseCase
import com.nyx.nyxchat.domain.model.CameraPermissionState
import com.nyx.nyxchat.domain.repository.QrScanRepository
import kotlinx.coroutines.CancellationException
import javax.inject.Inject

/**
 * Use case to check the current camera permission state
 */
class GetCameraPermissionStateUseCase @Inject constructor(
    private val qrScanRepository: QrScanRepository,
) : UseCase<Unit, GetCameraPermissionStateUseCase.Result> {

    sealed class Result {
        data class Success(val permissionState: CameraPermissionState) : Result()
        data class Error(val errorType: ErrorType) : Result()

        enum class ErrorType {
            PERMISSION_CHECK_FAILED,
            UNKNOWN_ERROR,
        }
    }

    override suspend fun invoke(params: Unit): Result = try {
        val permissionState = qrScanRepository.getCameraPermissionState()
        Result.Success(permissionState)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.Error(Result.ErrorType.PERMISSION_CHECK_FAILED)
    }
}

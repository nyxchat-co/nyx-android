package com.nyx.nyxchat.domain.qr.usecase

import com.nyx.nyxchat.domain.UseCase
import com.nyx.nyxchat.domain.model.CameraPermissionState
import com.nyx.nyxchat.domain.repository.QrScanRepository
import javax.inject.Inject

/**
 * Use case to request camera permission from the user
 */
class RequestCameraPermissionUseCase @Inject constructor(
    private val qrScanRepository: QrScanRepository,
) : UseCase<Unit, RequestCameraPermissionUseCase.Result> {

    sealed class Result {
        data class Success(val permissionState: CameraPermissionState) : Result()
        data class Error(val errorType: ErrorType) : Result()

        enum class ErrorType {
            PERMISSION_REQUEST_FAILED,
            UNKNOWN_ERROR,
        }
    }

    override suspend fun invoke(params: Unit): Result = try {
        val permissionState = qrScanRepository.requestCameraPermission()
        Result.Success(permissionState)
    } catch (e: Exception) {
        Result.Error(Result.ErrorType.PERMISSION_REQUEST_FAILED)
    }
}

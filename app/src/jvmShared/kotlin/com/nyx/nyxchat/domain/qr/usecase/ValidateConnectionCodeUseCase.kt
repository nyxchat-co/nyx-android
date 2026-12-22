package com.nyx.nyxchat.domain.qr.usecase

import com.nyx.nyxchat.domain.UseCase
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.repository.QrScanRepository
import kotlinx.coroutines.CancellationException
import javax.inject.Inject

/**
 * Use case to validate if a scanned QR code is a valid connection code
 */
class ValidateConnectionCodeUseCase @Inject constructor(
    private val qrScanRepository: QrScanRepository,
) : UseCase<String, ValidateConnectionCodeUseCase.Result> {

    sealed class Result {
        data class Success(val isValid: Boolean) : Result()
        data class Error(val errorType: ErrorType) : Result()

        enum class ErrorType {
            VALIDATION_FAILED,
            INVALID_FORMAT,
            UNKNOWN_ERROR,
        }
    }

    override suspend fun invoke(params: String): Result = try {
        when (val result = qrScanRepository.validateConnectionCode(params)) {
            is com.nyx.nyxchat.domain.model.Result.Success -> Result.Success(result.data)
            is com.nyx.nyxchat.domain.model.Result.Error -> Result.Error(Result.ErrorType.VALIDATION_FAILED)
            is com.nyx.nyxchat.domain.model.Result.Loading -> Result.Error(Result.ErrorType.UNKNOWN_ERROR)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.Error(Result.ErrorType.UNKNOWN_ERROR)
    }
}

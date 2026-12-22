package com.nyx.nyxchat.domain.auth.usecase

import com.nyx.nyxchat.domain.UseCase
import com.nyx.nyxchat.domain.model.AuthenticationResult
import com.nyx.nyxchat.domain.model.FailureReason
import com.nyx.nyxchat.domain.repository.SecurityRepository
import javax.inject.Inject

/**
 * Use case for validating user PIN during authentication.
 *
 * This use case handles PIN validation with proper error handling and lockout support.
 * It delegates to the SecurityRepository for actual PIN verification and returns
 * domain-specific results that can be easily consumed by the presentation layer.
 *
 * @property securityRepository Repository for security operations
 */
class ValidatePinUseCase
@Inject
constructor(
    private val securityRepository: SecurityRepository,
) : UseCase<ValidatePinUseCase.Params, ValidatePinUseCase.Result> {
    /**
     * Parameters for PIN validation.
     *
     * @property enteredPin The PIN entered by the user
     */
    data class Params(
        val enteredPin: String,
    ) {
        /** Keeps the PIN out of logs and crash reports. */
        override fun toString(): String = "Params(enteredPin=<${enteredPin.length} characters>)"
    }

    /**
     * Result of PIN validation operation.
     */
    sealed class Result {
        /** PIN validation successful */
        object Success : Result()

        /** PIN is invalid */
        object InvalidPin : Result()

        /** App is locked out due to too many failed attempts */
        data class LockedOut(val remainingSeconds: Long) : Result()

        /** An error occurred during validation */
        data class Error(val errorType: ErrorType) : Result()

        enum class ErrorType {
            AUTHENTICATION_FAILED,
            VALIDATION_ERROR,

            /** The phone must be unlocked with its own PIN or pattern before the vault can be checked. */
            DEVICE_UNLOCK_NEEDED,
        }
    }

    /**
     * Validates the provided PIN.
     *
     * @param params Contains the PIN to validate
     * @return [Result] indicating the outcome of validation
     */
    override suspend fun invoke(params: Params): Result = try {
        when (val authResult = securityRepository.verifyPin(params.enteredPin)) {
            is AuthenticationResult.Success -> Result.Success
            is AuthenticationResult.Failure -> {
                when (authResult.reason) {
                    FailureReason.INVALID_CREDENTIALS -> Result.InvalidPin
                    FailureReason.DEVICE_UNLOCK_NEEDED -> Result.Error(Result.ErrorType.DEVICE_UNLOCK_NEEDED)
                    else -> Result.Error(Result.ErrorType.AUTHENTICATION_FAILED)
                }
            }
            is AuthenticationResult.LockedOut -> Result.LockedOut(authResult.remainingSeconds)
        }
    } catch (e: Exception) {
        Result.Error(Result.ErrorType.VALIDATION_ERROR)
    }
}

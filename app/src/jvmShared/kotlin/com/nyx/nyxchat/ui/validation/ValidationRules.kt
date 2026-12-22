package com.nyx.nyxchat.ui.validation

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.constants.ErrorMessages
import com.nyx.nyxchat.domain.auth.model.PinPolicy
import com.nyx.nyxchat.domain.model.AppError

/**
 * Validation result that can be either valid or an error
 */
sealed class ValidationResult {
    object Valid : ValidationResult()

    data class Invalid(val error: AppError.ValidationError) : ValidationResult()
}

/**
 * Common validation rules
 */
object ValidationRules {
    /**
     * Validates a PIN against [PinPolicy]
     */
    fun validatePin(pin: String): ValidationResult = when {
        pin.isEmpty() ->
            ValidationResult.Invalid(
                AppError.ValidationError(
                    messageResId = ErrorMessages.Auth.PIN_REQUIRED,
                    field = "pin",
                ),
            )
        !PinPolicy.isValid(pin) ->
            ValidationResult.Invalid(
                AppError.ValidationError(
                    messageResId = ErrorMessages.Auth.PIN_INVALID_LENGTH,
                    field = "pin",
                ),
            )
        else -> ValidationResult.Valid
    }

    /**
     * Validates display name
     */
    fun validateDisplayName(name: String): ValidationResult = when {
        name.isEmpty() ->
            ValidationResult.Invalid(
                AppError.ValidationError(
                    messageResId = ErrorMessages.Validation.DISPLAY_NAME_REQUIRED,
                    field = "displayName",
                ),
            )
        name.length < AppConstants.Validation.MIN_DISPLAY_NAME_LENGTH ->
            ValidationResult.Invalid(
                AppError.ValidationError(
                    messageResId = ErrorMessages.Validation.DISPLAY_NAME_TOO_SHORT,
                    field = "displayName",
                ),
            )
        name.length > AppConstants.Validation.MAX_DISPLAY_NAME_LENGTH ->
            ValidationResult.Invalid(
                AppError.ValidationError(
                    messageResId = ErrorMessages.Validation.DISPLAY_NAME_TOO_LONG,
                    field = "displayName",
                ),
            )
        !name.matches(Regex(AppConstants.Validation.DISPLAY_NAME_PATTERN)) ->
            ValidationResult.Invalid(
                AppError.ValidationError(
                    messageResId = ErrorMessages.Validation.DISPLAY_NAME_INVALID_CHARS,
                    field = "displayName",
                ),
            )
        else -> ValidationResult.Valid
    }

    /**
     * Validates message content
     */
    fun validateMessage(message: String): ValidationResult = when {
        message.isEmpty() ->
            ValidationResult.Invalid(
                AppError.ValidationError(
                    messageResId = ErrorMessages.Validation.MESSAGE_EMPTY,
                    field = "message",
                ),
            )
        message.length > AppConstants.Validation.MAX_MESSAGE_LENGTH ->
            ValidationResult.Invalid(
                AppError.ValidationError(
                    messageResId = ErrorMessages.Validation.MESSAGE_TOO_LONG,
                    field = "message",
                ),
            )
        else -> ValidationResult.Valid
    }
}

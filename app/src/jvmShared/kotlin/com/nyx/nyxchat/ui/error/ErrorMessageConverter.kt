package com.nyx.nyxchat.ui.error

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.res.stringResource
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.constants.ErrorMessages
import com.nyx.nyxchat.domain.model.AppError

/**
 * Text for the global error banner, held by the ViewModel and resolved in the Composable.
 *
 * The ViewModel keeps a resource id rather than a String so the banner follows the app language,
 * and stays free of a `Context`.
 */
@Immutable
sealed interface BannerMessage {
    /**
     * A localized string. [formatArgs] fills the `%d` placeholders of the few keys that have
     * them; only `Int` arguments are ever put here.
     */
    @Immutable
    data class Resource(
        @StringRes val resId: Int,
        val formatArgs: List<Any> = emptyList(),
    ) : BannerMessage
}

/** Resolves the banner text in the current app language. */
@Composable
fun BannerMessage.resolve(): String = when (this) {
    is BannerMessage.Resource -> stringResource(resId, *formatArgs.toTypedArray())
}

/**
 * Maps an [AppError] onto the localized banner copy in `ErrorMessages`.
 *
 * The domain `message` is English written for logs: it selects the key, and the banner always
 * shows app copy.
 */
fun AppError.toBannerMessage(): BannerMessage.Resource = when (this) {
    is AppError.NetworkError -> BannerMessage.Resource(ErrorMessages.Network.NO_INTERNET)
    is AppError.AuthenticationError -> BannerMessage.Resource(
        when {
            message.contains("pin", ignoreCase = true) -> ErrorMessages.Auth.PIN_INCORRECT_RETRY
            message.contains("biometric", ignoreCase = true) -> ErrorMessages.Auth.BIOMETRIC_FAILED
            else -> ErrorMessages.Auth.AUTHENTICATION_FAILED
        },
    )
    is AppError.BiometricError -> BannerMessage.Resource(
        when (errorCode) {
            BiometricErrorCode.HW_UNAVAILABLE -> ErrorMessages.Biometric.HARDWARE_UNAVAILABLE
            BiometricErrorCode.NO_BIOMETRICS -> ErrorMessages.Biometric.NONE_ENROLLED
            BiometricErrorCode.USER_CANCELED -> ErrorMessages.Biometric.CANCELLED
            BiometricErrorCode.LOCKOUT -> ErrorMessages.Biometric.LOCKOUT
            BiometricErrorCode.LOCKOUT_PERMANENT -> ErrorMessages.Biometric.LOCKOUT_PERMANENT
            else -> ErrorMessages.Auth.BIOMETRIC_ERROR
        },
    )
    is AppError.DatabaseError -> BannerMessage.Resource(ErrorMessages.Storage.SAVE_FAILED)
    is AppError.ValidationError -> toValidationMessage()
    is AppError.CryptoError -> BannerMessage.Resource(
        when {
            message.contains("DID", ignoreCase = true) -> ErrorMessages.Crypto.IDENTIFIER_FAILED
            message.contains("encrypt", ignoreCase = true) -> ErrorMessages.Messaging.ENCRYPT_FAILED
            message.contains("decrypt", ignoreCase = true) -> ErrorMessages.Messaging.DECRYPT_FAILED
            else -> ErrorMessages.Crypto.FAILED
        },
    )
    // "unpack" is tested first: every unpack message also contains "pack".
    is AppError.MessageError -> BannerMessage.Resource(
        when {
            message.contains("unpack", ignoreCase = true) -> ErrorMessages.Messaging.DECRYPT_FAILED
            message.contains("pack", ignoreCase = true) -> ErrorMessages.Messaging.ENCRYPT_FAILED
            message.contains("send", ignoreCase = true) -> ErrorMessages.Messaging.SEND_FAILED
            else -> ErrorMessages.Messaging.FAILED
        },
    )
    is AppError.CameraError -> BannerMessage.Resource(
        when {
            message.contains("hardware", ignoreCase = true) -> ErrorMessages.Camera.UNAVAILABLE
            message.contains("permission", ignoreCase = true) -> ErrorMessages.Camera.PERMISSION_REQUIRED
            message.contains("initialization", ignoreCase = true) -> ErrorMessages.Camera.INIT_FAILED
            message.contains("detection", ignoreCase = true) -> ErrorMessages.Camera.DETECTION_FAILED
            else -> ErrorMessages.Camera.GENERIC
        },
    )
    is AppError.DirectoryUnavailable -> BannerMessage.Resource(ErrorMessages.Whistles.DIRECTORY_UNAVAILABLE)
    is AppError.DirectorySignatureInvalid -> BannerMessage.Resource(ErrorMessages.Whistles.SIGNATURE_INVALID)
    is AppError.DirectoryExpired -> BannerMessage.Resource(ErrorMessages.Whistles.DIRECTORY_EXPIRED)
    is AppError.DirectoryEntryChanged -> BannerMessage.Resource(ErrorMessages.Whistles.ENTRY_CHANGED)
    is AppError.OrganizationInactive -> BannerMessage.Resource(ErrorMessages.Whistles.ORGANIZATION_INACTIVE)
    is AppError.ActionFailed -> BannerMessage.Resource(messageResId)
    is AppError.GeneralError -> BannerMessage.Resource(ErrorMessages.General.OPERATION_FAILED)
    is AppError.UnknownError -> BannerMessage.Resource(ErrorMessages.General.SOMETHING_WENT_WRONG)
}

/**
 * `ValidationRules` already names the exact message in [AppError.ValidationError.messageResId];
 * that id wins, with its `%d` filled in. An error built without one falls back to the field.
 */
private fun AppError.ValidationError.toValidationMessage(): BannerMessage.Resource {
    val resId = messageResId
    if (resId != null) return BannerMessage.Resource(resId, validationFormatArgs(resId))

    return when (field) {
        "pin" -> BannerMessage.Resource(
            ErrorMessages.Auth.PIN_INVALID_LENGTH,
            listOf(AppConstants.Security.PIN_LENGTH),
        )
        "displayName" -> BannerMessage.Resource(ErrorMessages.Validation.DISPLAY_NAME_REQUIRED)
        else -> BannerMessage.Resource(ErrorMessages.Validation.INVALID_INPUT)
    }
}

/** The number each `%d` validation message quotes; every other validation key takes none. */
private fun validationFormatArgs(@StringRes resId: Int): List<Any> = when (resId) {
    ErrorMessages.Auth.PIN_INVALID_LENGTH -> listOf(AppConstants.Security.PIN_LENGTH)
    ErrorMessages.Validation.DISPLAY_NAME_TOO_SHORT -> listOf(AppConstants.Validation.MIN_DISPLAY_NAME_LENGTH)
    ErrorMessages.Validation.DISPLAY_NAME_TOO_LONG -> listOf(AppConstants.Validation.MAX_DISPLAY_NAME_LENGTH)
    else -> emptyList()
}

/** The values of `androidx.biometric.BiometricPrompt.ERROR_*`, which the domain carries as plain integers. */
internal object BiometricErrorCode {
    const val HW_UNAVAILABLE = 1
    const val LOCKOUT = 7
    const val LOCKOUT_PERMANENT = 9
    const val USER_CANCELED = 10
    const val NO_BIOMETRICS = 11
}

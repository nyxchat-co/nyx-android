package com.nyx.nyxchat.domain.model

/**
 * Sealed class representing different types of errors in the application.
 *
 * All errors extend [Exception] to allow throwing when needed, but they
 * are typically used within [Result.Error] for type-safe error handling.
 *
 * @property message Human-readable error message
 * @property cause The underlying cause of the error, if any
 */
sealed class AppError(
    override val message: String,
    override val cause: Throwable? = null,
) : Exception(message, cause) {
    /**
     * Represents network-related errors.
     *
     * @property message Error description (default: "Network connection error")
     * @property cause The underlying network exception
     */
    data class NetworkError(
        override val message: String = "Network connection error",
        override val cause: Throwable? = null,
    ) : AppError(message, cause)

    data class AuthenticationError(
        override val message: String = "Authentication failed",
        override val cause: Throwable? = null,
    ) : AppError(message, cause)

    /**
     * Represents biometric authentication errors.
     *
     * @property message Error description
     * @property errorCode Platform-specific biometric error code
     * @property cause The underlying exception
     */
    data class BiometricError(
        override val message: String = "Biometric authentication failed",
        val errorCode: Int? = null,
        override val cause: Throwable? = null,
    ) : AppError(message, cause)

    data class DatabaseError(
        override val message: String = "Database operation failed",
        override val cause: Throwable? = null,
    ) : AppError(message, cause)

    /**
     * Represents input validation errors.
     *
     * @property message Error description
     * @property messageResId String resource ID for the error message
     * @property field The field that failed validation, if applicable
     * @property cause The underlying exception
     */
    data class ValidationError(
        override val message: String = "Validation failed",
        val messageResId: Int? = null,
        val field: String? = null,
        override val cause: Throwable? = null,
    ) : AppError(message, cause)

    /**
     * Represents cryptographic operation errors.
     *
     * @property message Error description
     * @property cause The underlying exception
     */
    data class CryptoError(
        override val message: String = "Cryptographic operation failed",
        override val cause: Throwable? = null,
    ) : AppError(message, cause)

    /**
     * Represents messaging-related errors.
     *
     * @property message Error description
     * @property cause The underlying exception
     */
    data class MessageError(
        override val message: String = "Message operation failed",
        override val cause: Throwable? = null,
    ) : AppError(message, cause)

    /**
     * Represents camera-related errors.
     *
     * @property message Error description
     * @property cause The underlying exception
     */
    data class CameraError(
        override val message: String = "Camera operation failed",
        override val cause: Throwable? = null,
    ) : AppError(message, cause)

    /**
     * Represents general application errors that don't fit other categories.
     *
     * @property message Error description
     * @property cause The underlying exception
     */
    data class GeneralError(
        override val message: String = "Operation failed",
        override val cause: Throwable? = null,
    ) : AppError(message, cause)

    /**
     * The signed organisation directory could not be reached or the mediator answered with
     * something other than a usable document (network failure, 5xx, 404, unreadable body).
     *
     * Distinct from [DirectorySignatureInvalid]: this one is retryable and says nothing about
     * whether the data we did receive can be trusted.
     */
    data class DirectoryUnavailable(
        override val message: String = "Organisation directory is unavailable",
        override val cause: Throwable? = null,
    ) : AppError(message, cause)

    /**
     * A directory document arrived but did not verify: unknown `sig.key_id`, an algorithm other
     * than Ed25519, a signature that does not check out, a non-integral number, or a field that
     * fails its shape rule.
     *
     * `docs/protocols/whistles.md`, "Signed directory" rejects such a document as a whole — nothing from it is
     * rendered or cached — so this is a hard stop, never a retry.
     */
    data class DirectorySignatureInvalid(
        override val message: String = "Organisation directory signature is invalid",
        override val cause: Throwable? = null,
    ) : AppError(message, cause)

    /**
     * A directory document verified but is past its signed `expires_at`. Nothing is forged: either
     * the signer has not published a newer document, or the device clock is ahead. New whistles
     * are refused until a newer document arrives; the cached list stays readable.
     */
    data class DirectoryExpired(
        override val message: String = "Organisation directory has expired",
        override val cause: Throwable? = null,
    ) : AppError(message, cause)

    /**
     * The organisation's directory entry now carries a different opener DID than the entry the
     * user read. The send was refused; the user has to see the fresh entry before deciding again.
     *
     * Distinct from [DirectorySignatureInvalid]: the document verified, so nothing is forged, and
     * the way out is to refresh the entry, not to give up on the directory.
     */
    data class DirectoryEntryChanged(
        override val message: String = "Organisation entry changed since it was read",
        override val cause: Throwable? = null,
    ) : AppError(message, cause)

    /**
     * The organisation verified fine but is not accepting whistles (`active == false`).
     *
     * Checked immediately before a whistle opens (`docs/protocols/whistles.md`, "Signed directory"), so a directory
     * entry cached while the organisation was still open cannot be used against it.
     */
    data class OrganizationInactive(
        override val message: String = "Organisation is not accepting whistles",
        override val cause: Throwable? = null,
    ) : AppError(message, cause)

    /**
     * Something the user asked for failed, and the screen that asked has its own words for it.
     *
     * @property messageResId String resource of the banner text; the [message] is English for logs
     */
    data class ActionFailed(
        override val message: String = "Action failed",
        val messageResId: Int,
        override val cause: Throwable? = null,
    ) : AppError(message, cause)

    data class UnknownError(
        override val message: String = "An unknown error occurred",
        override val cause: Throwable? = null,
    ) : AppError(message, cause)
}

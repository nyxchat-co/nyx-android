package com.nyx.nyxchat.domain.model

/**
 * Result of an authentication attempt.
 */
sealed class AuthenticationResult {
    /** Authentication was successful */
    object Success : AuthenticationResult()

    /** Authentication failed for a specific reason */
    data class Failure(val reason: FailureReason) : AuthenticationResult()

    /** App is locked out due to too many failed attempts */
    data class LockedOut(val remainingSeconds: Long) : AuthenticationResult()
}

/**
 * Specific reasons for authentication failure.
 */
enum class FailureReason {
    /** Provided credentials (PIN, password) are incorrect */
    INVALID_CREDENTIALS,

    /** Biometric data doesn't match enrolled data */
    BIOMETRIC_NOT_RECOGNIZED,

    /** Biometric hardware error or unavailable */
    BIOMETRIC_ERROR,

    /** User cancelled the authentication attempt */
    USER_CANCELLED,

    /** System-level error occurred */
    SYSTEM_ERROR,

    /** The phone is unlocked but its Keystore is not (a fingerprint unlock on some phones): unlocking the phone with its PIN or pattern lets the next try through. */
    DEVICE_UNLOCK_NEEDED,
}

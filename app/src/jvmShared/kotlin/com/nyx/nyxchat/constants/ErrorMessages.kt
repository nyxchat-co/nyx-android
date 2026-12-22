package com.nyx.nyxchat.constants

import com.nyx.nyxchat.R

/**
 * Centralized error messages for consistent user communication.
 *
 * This object provides the resource IDs for error messages defined in `strings.xml`,
 * `strings_errors.xml` (the global error banner copy) and `strings_whistles.xml`. Code that shows
 * an error to the user references these names rather than `R.string` directly, so this catalog
 * stays the single place that lists every error the app can show.
 */
object ErrorMessages {
    /**
     * Authentication error messages
     */
    object Auth {
        val PIN_REQUIRED = R.string.error_pin_required
        val PIN_INVALID_LENGTH = R.string.error_pin_invalid_length
        val PIN_INCORRECT_RETRY = R.string.error_pin_incorrect_retry
        val AUTHENTICATION_FAILED = R.string.error_authentication_failed_retry
        val BIOMETRIC_ERROR = R.string.error_biometric_error
        val BIOMETRIC_FAILED = R.string.error_biometric_failed
    }

    /**
     * Biometric prompt outcomes, one per `BiometricPrompt.ERROR_*` code the banner names
     */
    object Biometric {
        val HARDWARE_UNAVAILABLE = R.string.error_biometric_hardware_unavailable
        val NONE_ENROLLED = R.string.error_biometric_none_enrolled
        val CANCELLED = R.string.error_biometric_cancelled
        val LOCKOUT = R.string.error_biometric_lockout
        val LOCKOUT_PERMANENT = R.string.error_biometric_lockout_permanent
    }

    /**
     * Validation error messages
     */
    object Validation {
        val DISPLAY_NAME_REQUIRED = R.string.error_display_name_required
        val DISPLAY_NAME_TOO_SHORT = R.string.error_display_name_too_short
        val DISPLAY_NAME_TOO_LONG = R.string.error_display_name_too_long
        val DISPLAY_NAME_INVALID_CHARS = R.string.error_display_name_invalid_chars
        val MESSAGE_EMPTY = R.string.error_message_empty
        val MESSAGE_TOO_LONG = R.string.error_message_too_long
        val INVALID_INPUT = R.string.error_invalid_input
    }

    /**
     * Network error messages
     */
    object Network {
        val NO_INTERNET = R.string.error_no_internet
        val NEEDS_CONNECTION = R.string.error_needs_connection
        val UNKNOWN_ERROR = R.string.error_unknown_error
    }

    /**
     * Security error messages
     */
    object Security {
        val PERMISSION_DENIED = R.string.error_permission_denied
    }

    /**
     * Storage error messages
     */
    object Storage {
        val SAVE_FAILED = R.string.error_database_save_failed
    }

    /**
     * Cryptographic operation error messages
     */
    object Crypto {
        val IDENTIFIER_FAILED = R.string.error_crypto_identifier_failed
        val FAILED = R.string.error_crypto_failed
    }

    /**
     * Messaging error messages
     */
    object Messaging {
        val ENCRYPT_FAILED = R.string.error_message_encrypt_failed
        val DECRYPT_FAILED = R.string.error_message_decrypt_failed
        val SEND_FAILED = R.string.error_message_send_failed
        val FAILED = R.string.error_message_failed
    }

    /**
     * Camera and QR scanning error messages
     */
    object Camera {
        val UNAVAILABLE = R.string.error_camera_unavailable
        val PERMISSION_REQUIRED = R.string.error_camera_permission_required
        val INIT_FAILED = R.string.error_camera_init_failed
        val DETECTION_FAILED = R.string.error_camera_detection_failed
        val GENERIC = R.string.error_camera_generic
    }

    /**
     * Whistle directory error messages, as the global banner names them. The Whistles screens
     * word the same failures per screen through `WhistleError`.
     */
    object Whistles {
        val DIRECTORY_UNAVAILABLE = R.string.whistles_error_directory_unavailable
        val SIGNATURE_INVALID = R.string.whistles_error_signature_invalid
        val DIRECTORY_EXPIRED = R.string.whistles_error_directory_expired
        val ENTRY_CHANGED = R.string.whistles_error_entry_changed
        val ORGANIZATION_INACTIVE = R.string.whistles_error_org_inactive
    }

    /**
     * General error messages
     */
    object General {
        val SOMETHING_WENT_WRONG = R.string.error_general_something_wrong
        val OPERATION_FAILED = R.string.error_general_operation_failed
    }

    /**
     * Success messages
     */
    object Success {
        val MESSAGE_SENT = R.string.success_message_sent
    }
}

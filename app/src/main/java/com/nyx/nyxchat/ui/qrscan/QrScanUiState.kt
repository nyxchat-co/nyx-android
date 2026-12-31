package com.nyx.nyxchat.ui.qrscan

import androidx.annotation.StringRes
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.model.CameraPermissionState
import com.nyx.nyxchat.domain.model.InviteKeys

/**
 * Data class representing parsed QR code data
 */
data class ScannedQrData(
    val did: String,
    val nonce: String,
    val name: String,
    /** The `rk` of the code: the inviter's keys to start the Olm session from, with the fingerprint of its ML-KEM key. */
    val keys: InviteKeys,
    /** How the code reached this device (`ScanIntake`). */
    val intake: String,
)

/**
 * What went wrong on the QR scan screen. It carries no text: a screen that shows it maps each case
 * to a string resource, and nothing scanned or returned by a lower layer (DIDs, the payload, an
 * exception's message) can reach the UI through it.
 */
enum class QrScanError {
    /** The device has no camera; codes can still be entered by hand. */
    NO_CAMERA,

    /** The camera hardware check itself failed; treated as no camera. */
    CAMERA_CHECK_FAILED,

    /** The camera permission state could not be read. */
    PERMISSION_CHECK_FAILED,

    /** The scanner reported an error for a frame. */
    SCAN_FAILED,

    /** Scanning could not be started. */
    START_FAILED,

    /** The scanned code is not a connection code. */
    INVALID_FORMAT,

    /** The scanned code could not be validated. */
    VALIDATION_FAILED,

    /** The code passed validation but its payload did not parse. */
    PARSE_FAILED,

    /** No server DID is on file. */
    SERVER_DID_UNAVAILABLE,

    /** The pairwise DID for the contact could not be generated. */
    DID_GENERATION_FAILED,

    /** DID generation answered with a state it never should. */
    UNEXPECTED_STATE,

    /** The phone has no network, so nothing can be sent. */
    NO_INTERNET,

    /** The phone has a network and Nyx did not connect over it. */
    NO_CONNECTION,

    /** The AUTH message could not be sent. */
    AUTH_SEND_FAILED,

    /** No user profile is stored. */
    NO_PROFILE,

    /** The PENDING conversation could not be created. */
    CONVERSATION_CREATE_FAILED,

    /** The INVITE could not be sent. */
    INVITATION_SEND_FAILED,

    /** The invite link was no longer waiting when Add was tapped, or carried no readable name. */
    LINK_INVALID,

    /** The mediator holds no key for the code (it expired, or the mediator cannot serve one) or a key that is not the code's: the code is no longer valid. */
    CODE_NO_LONGER_VALID,

    /** This is a linked device and its main device did not answer the scanned code. */
    MAIN_DEVICE_AWAY,

    /** This is a linked device, and its main device already has a chat with the code's owner. */
    ALREADY_CONTACT,

    /** This is a linked device at Maximum: a code is taken on the main device only. */
    MAIN_DEVICE_ONLY,
}

/**
 * The line the scanner shows for each error: every value has its own copy or shares one with the
 * errors that read the same to a person. The `when` has no `else`, so a new value fails to
 * compile until it has a message.
 */
@StringRes
fun QrScanError.messageRes(): Int = when (this) {
    QrScanError.NO_CAMERA,
    QrScanError.CAMERA_CHECK_FAILED,
    -> R.string.error_camera_unavailable
    QrScanError.PERMISSION_CHECK_FAILED,
    QrScanError.START_FAILED,
    -> R.string.error_camera_init_failed
    QrScanError.SCAN_FAILED -> R.string.error_camera_detection_failed
    QrScanError.INVALID_FORMAT -> R.string.qr_scan_error_invalid_code
    QrScanError.VALIDATION_FAILED -> R.string.qr_scan_error_validation_failed
    QrScanError.PARSE_FAILED -> R.string.qr_scan_error_parse_failed
    QrScanError.SERVER_DID_UNAVAILABLE,
    QrScanError.DID_GENERATION_FAILED,
    QrScanError.UNEXPECTED_STATE,
    QrScanError.AUTH_SEND_FAILED,
    -> R.string.qr_scan_error_setup_failed
    QrScanError.NO_INTERNET -> R.string.error_no_internet
    QrScanError.NO_CONNECTION -> R.string.error_needs_connection
    QrScanError.NO_PROFILE -> R.string.qr_generate_error_no_profile
    QrScanError.CONVERSATION_CREATE_FAILED -> R.string.qr_scan_error_chat_create_failed
    QrScanError.INVITATION_SEND_FAILED -> R.string.qr_scan_error_invite_send_failed
    QrScanError.LINK_INVALID -> R.string.invite_link_invalid
    QrScanError.CODE_NO_LONGER_VALID -> R.string.invite_error_no_longer_valid
    QrScanError.MAIN_DEVICE_AWAY -> R.string.word_code_error_main_device
    QrScanError.ALREADY_CONTACT -> R.string.qr_scan_error_already_contact
    QrScanError.MAIN_DEVICE_ONLY -> R.string.maximum_from_main_device
}

/** Why a typed one-time code was not sent, or sent and refused. The text of the code never travels with it. */
sealed interface CodeEntryProblem {
    /** The word at [position], counted from 1, is not one of the list. */
    data class UnknownWord(val position: Int) : CodeEntryProblem

    /** The words read but their check does not hold: one is wrong or out of place. */
    data object Checksum : CodeEntryProblem

    /** Not eight words and not 18 letters. */
    data object Length : CodeEntryProblem

    /** The code is not valid or was already used. */
    data object Invalid : CodeEntryProblem

    /** Too many tries; [retryAfterS] seconds, when the mediator said. */
    data class RateLimited(val retryAfterS: Long?) : CodeEntryProblem

    data object NoInternet : CodeEntryProblem

    /** The phone has a network and Nyx did not connect over it. */
    data object NoConnection : CodeEntryProblem

    /** The mediator could not be reached or something on this device failed; nothing says the code is bad. */
    data object Failed : CodeEntryProblem

    /** A linked device's request waits for the main device, which did not answer in time. */
    data object MainDeviceAway : CodeEntryProblem

    /** A linked device at Maximum: the code is taken on the main device only. */
    data object MainDeviceOnly : CodeEntryProblem
}

/** The code just read is the code of the contact [contactName], whose chat [conversationId] exists; [verifiable] after a camera scan, which the person may call "verified in person". */
class KnownContactFound(
    val conversationId: String,
    val contactName: String,
    val codeDid: String,
    val nonce: String,
    val verifiable: Boolean,
) {
    // The name and the chat are the contact's
    override fun toString(): String = "KnownContactFound(verifiable=$verifiable)"
}

/** The state of the code entry sheet. */
data class CodeEntryState(
    val isSending: Boolean = false,
    /** The request waits for a connection; nothing has left, and the sheet can still be closed. */
    val isConnecting: Boolean = false,
    val problem: CodeEntryProblem? = null,
    /** The request went out: the sheet says so and closes. */
    val sent: Boolean = false,
)

/**
 * UI state for the QR code scanning screen
 */
data class QrScanUiState(
    val isLoading: Boolean = false,
    val hasCameraHardware: Boolean = true, // Assume true until hardware check completes
    val cameraPermissionState: CameraPermissionState = CameraPermissionState.NOT_REQUESTED,
    val isScanning: Boolean = false,
    val scannedCode: String = "",
    val isValidCode: Boolean = false,
    val error: QrScanError? = null,
    val isProcessingCode: Boolean = false,
    /** The flow of a scanned code or a link waits for a connection. */
    val isConnecting: Boolean = false,
    val hasRequestedPermission: Boolean = false,
    // New fields for QR scan flow
    val scannedQrData: ScannedQrData? = null,
    val myDidForContact: String? = null,
    val isSendingAuth: Boolean = false,
    val isSendingInvite: Boolean = false,
    // The scanned code's recognition set is being read, to tell whether this is a contact already
    val isCheckingContact: Boolean = false,
    /** The scanned code is a contact's chat already: the host says so once and calls [QrScanViewModel.onKnownContactShown]. */
    val knownContact: KnownContactFound? = null,
    val connectionFlowComplete: Boolean = false,
    val lastScannedTime: Long = 0L,
    val scanCooldownMs: Long = 3000L, // 3 seconds cooldown between scans
    // Modal state for showing invite modal after QR scan
    val showInviteModal: Boolean = false,
    val scannedContactName: String = "",
    val isWebSocketConnected: Boolean = false,
    /** The sheet where a one-time word code is entered. */
    val codeEntry: CodeEntryState = CodeEntryState(),
) {

    /**
     * Whether to show camera permission request UI
     */
    val shouldRequestCameraPermission: Boolean
        get() = hasCameraHardware &&
            !hasRequestedPermission &&
            (
                cameraPermissionState == CameraPermissionState.NOT_REQUESTED ||
                    cameraPermissionState == CameraPermissionState.DENIED
                )

    /**
     * Whether to show camera preview for scanning (includes permission handling)
     */
    val shouldShowCameraPreview: Boolean
        get() = hasCameraHardware && (hasRequestedPermission || cameraPermissionState == CameraPermissionState.GRANTED)

    /**
     * Whether to show permission denied message
     */
    val shouldShowPermissionDenied: Boolean
        get() = hasCameraHardware && cameraPermissionState == CameraPermissionState.PERMANENTLY_DENIED
}

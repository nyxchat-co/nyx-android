package com.nyx.nyxchat.domain.transfer

/**
 * Why a device-to-device transfer ended without finishing. None of them carries an address, a key
 * or a code: the UI maps each to a fixed text.
 */
enum class TransferFailure {
    /** The scanned code is not a Nyx transfer code, is malformed, expired, or names a non-LAN address. */
    InvalidQr,

    /** The 120 second window of the code ran out, or the SAS was not confirmed in time. */
    Expired,

    /** The old phone has no private network address to listen on (no Wi-Fi, no hotspot). */
    NoNetwork,

    /** None of the addresses in the code accepted a connection. */
    Unreachable,

    /** The system of this device let no connection out: every dial met no route to an address of its own network, as macOS answers an app it keeps off that network. */
    Blocked,

    /** Every address answered that nobody listens there: the session behind the code is over. */
    Refused,

    /** The other side failed the key proof or the confirmation, so nothing was exchanged. */
    AuthFailed,

    /** The user of the old phone said the six digits do not match. */
    SasRejected,

    /** The other side sent something that is not the transfer protocol. */
    Protocol,

    /** The other side closed the connection before the transfer ended. */
    PeerClosed,

    /** The connection stalled. */
    TimedOut,

    /** This side cancelled. */
    Cancelled,

    /** Any other network error. */
    Io,
}

/**
 * The state of one transfer, the same type on both phones.
 *
 * Old phone: `Idle -> Listening(qr) -> Paired(sas) -> Confirmed -> Streaming(bytes) -> Done | Failed`.
 * New phone: `Idle -> Connecting -> Paired(sas) -> Confirmed -> Streaming(bytes) -> Done | Failed`.
 *
 * `Confirmed` on the new phone means the old phone's user confirmed the SAS and proved it holds the
 * session key. `Streaming.bytes` counts the archive bytes sent or received so far.
 * [Listening] and [Paired] carry secrets, so their `toString` says nothing.
 */
sealed interface TransferState {
    data object Idle : TransferState

    /** Old phone: listening, [qr] is the text to render as a QR code. */
    class Listening(val qr: String) : TransferState {
        override fun equals(other: Any?) = other is Listening && other.qr == qr
        override fun hashCode() = qr.hashCode()
        override fun toString() = "Listening"
    }

    /** New phone: dialing the addresses of the scanned code. */
    data object Connecting : TransferState

    /** Both sides hold a key; [sas] is the six digits to show and compare. */
    class Paired(val sas: String) : TransferState {
        override fun equals(other: Any?) = other is Paired && other.sas == sas
        override fun hashCode() = sas.hashCode()
        override fun toString() = "Paired"
    }

    data object Confirmed : TransferState

    data class Streaming(val bytes: Long) : TransferState

    data object Done : TransferState

    data class Failed(val reason: TransferFailure) : TransferState

    val isTerminal: Boolean get() = this is Done || this is Failed
}

/** Thrown by the transfer calls that suspend; [failure] is also the `Failed` state. */
class TransferException(val failure: TransferFailure, cause: Throwable? = null) : Exception(failure.name, cause)

package com.nyx.nyxchat.ui.backup

import androidx.annotation.StringRes
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.backup.BackupFailure
import com.nyx.nyxchat.domain.transfer.TransferFailure

/** The text a failed restore shows. */
@StringRes
fun BackupFailure.messageRes(): Int = when (this) {
    BackupFailure.WrongPassphrase -> R.string.backup_error_wrong_passphrase
    BackupFailure.Corrupt -> R.string.backup_error_corrupt
    BackupFailure.NewerSchema -> R.string.backup_error_newer
    BackupFailure.NotFreshInstall -> R.string.backup_error_not_fresh
    BackupFailure.NoSpace -> R.string.backup_error_no_space
    is BackupFailure.Io -> R.string.backup_error_io
}

/** The text a failed phone-to-phone transfer shows. */
@StringRes
fun TransferFailure.messageRes(): Int = when (this) {
    TransferFailure.InvalidQr -> R.string.transfer_error_invalid_qr
    TransferFailure.Expired -> R.string.transfer_error_expired
    TransferFailure.NoNetwork -> R.string.transfer_error_no_network
    TransferFailure.Unreachable, TransferFailure.Blocked, TransferFailure.Refused -> R.string.transfer_error_unreachable
    TransferFailure.AuthFailed -> R.string.transfer_error_auth_failed
    TransferFailure.SasRejected -> R.string.transfer_error_sas_rejected
    TransferFailure.Protocol -> R.string.transfer_error_protocol
    TransferFailure.PeerClosed -> R.string.transfer_error_peer_closed
    TransferFailure.TimedOut -> R.string.transfer_error_timed_out
    TransferFailure.Cancelled -> R.string.transfer_error_cancelled
    TransferFailure.Io -> R.string.transfer_error_io
}

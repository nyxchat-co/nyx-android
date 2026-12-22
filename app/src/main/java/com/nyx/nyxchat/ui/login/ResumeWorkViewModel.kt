package com.nyx.nyxchat.ui.login

import androidx.lifecycle.ViewModel
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.backup.BackupWriteRun
import com.nyx.nyxchat.ui.backup.BackupWriteState
import com.nyx.nyxchat.ui.transfer.SendTransferRun
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

/**
 * Tells the login screen which screen to open after the unlock: the app lock clears the screens,
 * but a device transfer or a backup write goes on without them, and the user comes back to it.
 */
@HiltViewModel
class ResumeWorkViewModel @Inject constructor(
    private val transfer: SendTransferRun,
    private val backup: BackupWriteRun,
) : ViewModel() {
    /** The route of the transfer or backup screen that has a state to show, or null. */
    fun routeToResume(): String? = when {
        transfer.hasStateToShow -> Destinations.TRANSFER_SEND
        backup.state.value != BackupWriteState.Idle -> Destinations.BACKUP_CREATE
        else -> null
    }
}

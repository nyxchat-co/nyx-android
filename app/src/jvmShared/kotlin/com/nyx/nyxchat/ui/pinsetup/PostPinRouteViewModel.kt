package com.nyx.nyxchat.ui.pinsetup

import androidx.lifecycle.ViewModel
import com.nyx.nyxchat.domain.backup.RestoreFlowStore
import com.nyx.nyxchat.domain.backup.RestoreMode
import com.nyx.nyxchat.ui.Destinations
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

/**
 * Where onboarding goes once the PIN is saved: the choice of a privacy level, which leads on to the
 * appearance and biometrics steps, or, when the user chose to restore on Welcome ([RestoreFlowStore]), the restore
 * screen instead of the profile steps.
 */
@HiltViewModel
class PostPinRouteViewModel @Inject constructor(
    private val flow: RestoreFlowStore,
) : ViewModel() {
    /** The route to open after the PIN, and whether it replaces the PIN screen on the stack. */
    fun nextRoute(): String = when (flow.mode.value) {
        RestoreMode.FromFile -> Destinations.RESTORE_FILE
        RestoreMode.FromTransfer -> Destinations.RESTORE_TRANSFER
        RestoreMode.LinkDevice -> Destinations.PRIVACY_LEVEL_SETUP
        null -> Destinations.PRIVACY_LEVEL_SETUP
    }

    val isRestore: Boolean get() = flow.mode.value != null
}

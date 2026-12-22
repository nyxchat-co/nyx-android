package com.nyx.nyxchat.ui.security

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.security.model.DeviceIntegrity
import com.nyx.nyxchat.ui.components.InfoModal

/**
 * Tells the user that the phone or this copy of the app is not safe. A high-risk warning stays up
 * and offers only the way out of the app; any other one can be accepted or tapped away.
 */
@Composable
fun SecurityWarningDialog(
    securityState: DeviceIntegrity,
    onAcknowledge: () -> Unit,
    onDismiss: () -> Unit,
    onExitApp: () -> Unit,
) {
    val exitOnly = securityState.threatLevel >= DeviceIntegrity.ThreatLevel.HIGH
    InfoModal(
        isVisible = true,
        title = stringResource(securityState.warningTitle(exitOnly)),
        message = stringResource(securityState.warningMessage(exitOnly)),
        primaryButtonText = stringResource(if (exitOnly) R.string.button_exit_app else R.string.button_i_understand),
        onPrimaryClick = if (exitOnly) onExitApp else onAcknowledge,
        onDismiss = onDismiss,
        isDismissible = !exitOnly,
    )
}

@StringRes
private fun DeviceIntegrity.warningTitle(exitOnly: Boolean): Int = when {
    exitOnly && isRooted -> R.string.security_title_phone_blocked
    exitOnly -> R.string.security_title_app_changed
    else -> R.string.security_title_phone_unsafe
}

@StringRes
private fun DeviceIntegrity.warningMessage(exitOnly: Boolean): Int = when {
    exitOnly && isRooted -> R.string.security_msg_phone_blocked
    exitOnly -> R.string.security_msg_app_changed
    isRooted -> R.string.security_msg_phone_rooted
    else -> R.string.security_msg_app_watched
}

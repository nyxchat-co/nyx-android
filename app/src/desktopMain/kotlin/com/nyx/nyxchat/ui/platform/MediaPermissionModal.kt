package com.nyx.nyxchat.ui.platform

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.components.InfoModal
import com.nyx.nyxchat.utils.logging.Logger
import java.io.IOException

private const val PRIVACY_PANE = "x-apple.systempreferences:com.apple.preference.security?Privacy_"

/** The page of System Settings where the person lifts the refusal of [permission], or null where the system has no such page. */
internal fun privacySettingsUri(permission: AppPermission): String? = when (permission) {
    AppPermission.Microphone -> PRIVACY_PANE + "Microphone"
    AppPermission.Camera -> PRIVACY_PANE + "Camera"
    AppPermission.Notifications -> null
}

/** Says that the microphone or the camera is off for Nyx and opens the page that turns it on. */
@Composable
internal fun MediaPermissionModal(permission: AppPermission, onDismiss: () -> Unit) {
    val microphone = permission == AppPermission.Microphone
    InfoModal(
        isVisible = true,
        title = stringResource(if (microphone) R.string.permission_microphone_denied_title else R.string.permission_camera_denied_title),
        message = stringResource(if (microphone) R.string.permission_microphone_denied_message else R.string.permission_camera_denied_message),
        primaryButtonText = stringResource(R.string.call_screen_permission_open),
        secondaryButtonText = stringResource(R.string.button_cancel),
        onPrimaryClick = {
            privacySettingsUri(permission)?.let(::openSettingsPage)
            onDismiss()
        },
        onSecondaryClick = onDismiss,
        onDismiss = onDismiss,
    )
}

private fun openSettingsPage(uri: String) {
    if (!System.getProperty("os.name").startsWith("Mac")) return
    try {
        ProcessBuilder("open", uri).start()
    } catch (e: IOException) {
        Logger.w("MediaPermissionModal", "The settings page did not open: ${e.javaClass.simpleName}")
    }
}

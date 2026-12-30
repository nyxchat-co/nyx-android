package com.nyx.nyxchat.ui.security

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.security.model.DeviceIntegrity
import com.nyx.nyxchat.ui.components.InfoModal

/**
 * Tells the user what is not safe about the phone or this copy of the app. A high-risk warning stays
 * up and offers only the way out of the app; any other one can be accepted or tapped away.
 */
@Composable
fun SecurityWarningDialog(
    securityState: DeviceIntegrity,
    finding: DeviceIntegrity.Finding,
    onAcknowledge: () -> Unit,
    onDismiss: () -> Unit,
    onExitApp: () -> Unit,
) {
    val exitOnly = securityState.threatLevel >= DeviceIntegrity.ThreatLevel.HIGH
    val text = securityWarningText(finding, exitOnly)
    InfoModal(
        isVisible = true,
        title = stringResource(text.title),
        message = stringResource(text.message),
        primaryButtonText = stringResource(if (exitOnly) R.string.button_exit_app else R.string.button_i_understand),
        onPrimaryClick = if (exitOnly) onExitApp else onAcknowledge,
        onDismiss = onDismiss,
        isDismissible = !exitOnly,
    )
}

internal data class SecurityWarningText(
    @StringRes val title: Int,
    @StringRes val message: Int,
)

internal fun securityWarningText(finding: DeviceIntegrity.Finding, exitOnly: Boolean): SecurityWarningText = when (finding) {
    DeviceIntegrity.Finding.ROOTED -> if (exitOnly) {
        SecurityWarningText(R.string.security_title_phone_blocked, R.string.security_msg_phone_blocked)
    } else {
        SecurityWarningText(R.string.security_title_phone_rooted, R.string.security_msg_phone_rooted)
    }

    DeviceIntegrity.Finding.APP_CHANGED ->
        SecurityWarningText(R.string.security_title_app_changed, R.string.security_msg_app_changed)

    DeviceIntegrity.Finding.INJECTED_TOOL ->
        SecurityWarningText(R.string.security_title_injected_tool, R.string.security_msg_injected_tool)

    DeviceIntegrity.Finding.DEBUGGER ->
        SecurityWarningText(R.string.security_title_debugger, R.string.security_msg_debugger)

    DeviceIntegrity.Finding.TEST_BUILD ->
        SecurityWarningText(R.string.security_title_test_build, R.string.security_msg_test_build)

    DeviceIntegrity.Finding.EMULATOR ->
        SecurityWarningText(R.string.security_title_emulator, R.string.security_msg_emulator)
}

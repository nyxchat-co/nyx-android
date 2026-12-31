package com.nyx.nyxchat.ui.update

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.Dialog
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.InfoModal
import com.nyx.nyxchat.ui.components.LocalModalLook
import com.nyx.nyxchat.ui.components.WindowStatement
import com.nyx.nyxchat.ui.security.SecureDialogWindow
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.whistles.components.WhistleBanner
import com.nyx.nyxchat.ui.whistles.components.WhistleBannerAction

/** The strip itself: "Update Nyx to send and receive messages", with Update. */
@Composable
fun UpdateReadOnlyBanner(
    onUpdate: () -> Unit,
    modifier: Modifier = Modifier,
) {
    WhistleBanner(
        message = stringResource(R.string.update_required_composer_line),
        modifier = modifier,
        action = {
            WhistleBannerAction(
                label = stringResource(R.string.update_required_action),
                onClick = onUpdate,
            )
        },
    )
}

/**
 * The blocking sheet: not dismissed by Back or a tap outside, with the update as its action and
 * the read-only state as its only way out.
 */
@Composable
fun UpdateRequiredSheet(
    isVisible: Boolean,
    onUpdate: () -> Unit,
    onKeepReading: () -> Unit,
) {
    // A desktop window says it over all of itself, not on a panel
    val window = LocalModalLook.current.window
    if (window != null) {
        if (isVisible) {
            Dialog(onDismissRequest = {}, properties = window(false)) {
                SecureDialogWindow()
                WindowStatement(stringResource(R.string.update_required_title), stringResource(R.string.desktop_update_required_message)) {
                    FlatButton(text = stringResource(R.string.update_required_read_only), onClick = onKeepReading, size = ButtonSize.Window)
                    GlassButton(text = stringResource(R.string.update_required_action), onClick = onUpdate, size = ButtonSize.Window, icon = null)
                }
            }
        }
        return
    }
    InfoModal(
        isVisible = isVisible,
        title = stringResource(R.string.update_required_title),
        message = stringResource(R.string.update_required_message),
        primaryButtonText = stringResource(R.string.update_required_action),
        secondaryButtonText = stringResource(R.string.update_required_read_only),
        onPrimaryClick = onUpdate,
        onSecondaryClick = onKeepReading,
        onDismiss = {},
        isDismissible = false,
    )
}

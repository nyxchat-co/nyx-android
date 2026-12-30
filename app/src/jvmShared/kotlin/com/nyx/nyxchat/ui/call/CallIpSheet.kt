package com.nyx.nyxchat.ui.call

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.components.BottomSheetModal
import com.nyx.nyxchat.ui.components.ConfirmationActions
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.LocalModalLook
import com.nyx.nyxchat.ui.settings.components.SettingsDefaults
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions

private val WindowWidth = 440.dp

/** What a call that leaves Tor shows of the phone, asked once per call, on both sides, before the call permissions. */
@Composable
fun CallIpSheet(confirmLabel: String, onConfirm: () -> Unit, onDismiss: () -> Unit, windowDismissible: Boolean = true) {
    BottomSheetModal(title = stringResource(R.string.call_ip_title), onDismiss = onDismiss, windowWidth = WindowWidth, windowDismissible = windowDismissible) {
        val window = LocalModalLook.current.isWindow
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Dimensions.spacingSmall),
            // A window's row of buttons brings its own room above it
            verticalArrangement = Arrangement.spacedBy(if (window) Dimensions.textGap else Dimensions.spacingMedium),
        ) {
            Text(
                text = stringResource(if (LocalModalLook.current.isWindow) R.string.desktop_call_ip_message else R.string.call_ip_message),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = SettingsDefaults.SECONDARY_ALPHA),
                modifier = if (window) Modifier else Modifier.padding(bottom = Dimensions.sectionGap - Dimensions.spacingMedium),
            )
            if (window) {
                ConfirmationActions(confirmLabel, onConfirm, stringResource(R.string.call_ip_cancel), onDismiss)
            } else {
                GlassButton(
                    text = confirmLabel,
                    onClick = onConfirm,
                    fillMaxWidth = true,
                    icon = null,
                    size = ButtonSize.Medium,
                )
                FlatButton(
                    text = stringResource(R.string.call_ip_cancel),
                    onClick = onDismiss,
                    fillMaxWidth = true,
                    size = ButtonSize.Medium,
                )
            }
        }
    }
}

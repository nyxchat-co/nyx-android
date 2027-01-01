package com.nyx.nyxchat.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.devices.OwnDevice
import com.nyx.nyxchat.ui.components.ArmedWhileInFront
import com.nyx.nyxchat.ui.components.BottomSheetModal
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.settings.components.SettingsDefaults
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions

/** The sheet of the question. It comes up unasked, so for its first second in front nothing on it or beside it does anything ([ArmedWhileInFront]). */
@Composable
internal fun RelinkQuestion(
    devices: List<OwnDevice>,
    onUnlink: () -> Unit,
    onKeep: () -> Unit,
    onClose: () -> Unit,
    // Read inside the sheet: its window is the one a dialog over it takes the focus from
    windowFocused: @Composable () -> Boolean = { LocalWindowInfo.current.isWindowFocused },
) {
    var armed by remember { mutableStateOf(false) }
    BottomSheetModal(title = stringResource(R.string.max_anonymity_title), onDismiss = { if (armed) onClose() }) {
        ArmedWhileInFront(windowFocused()) { armed = it }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Dimensions.spacingSmall),
            verticalArrangement = Arrangement.spacedBy(Dimensions.spacingMedium),
        ) {
            Text(
                text = stringResource(R.string.max_anonymity_relink_devices, devices.joinToString { it.name }),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = SettingsDefaults.SECONDARY_ALPHA),
            )
            Text(
                text = stringResource(R.string.max_anonymity_relink_keep),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = SettingsDefaults.SECONDARY_ALPHA),
                modifier = Modifier.padding(bottom = Dimensions.sectionGap - Dimensions.spacingMedium),
            )
            GlassButton(
                text = stringResource(R.string.main_replaced_unlink_action),
                onClick = { if (armed) onUnlink() },
                fillMaxWidth = true,
                icon = null,
                size = ButtonSize.Medium,
            )
            FlatButton(
                text = stringResource(R.string.lock_screen_calls_not_now),
                onClick = { if (armed) onKeep() },
                fillMaxWidth = true,
                size = ButtonSize.Medium,
            )
        }
    }
}

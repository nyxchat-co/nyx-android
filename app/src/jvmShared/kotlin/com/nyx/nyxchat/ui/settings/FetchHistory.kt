package com.nyx.nyxchat.ui.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.devices.HistoryState
import com.nyx.nyxchat.ui.chats.HistoryBannerViewModel
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.settings.components.SettingsDefaults
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.transfer.linkedHistoryLines

/** What a linked device shows under Linked devices until its message history is known to be here: what it waits for, or the button that asks the main device for it. */
@Composable
fun FetchHistorySection(viewModel: HistoryBannerViewModel = hiltViewModel()) {
    val state = viewModel.state.collectAsStateWithLifecycle().value ?: return
    if (state == HistoryState.SETTLED) return
    val lines = linkedHistoryLines(state)
    Text(
        text = stringResource(lines.hint?.takeIf { state.stalled } ?: lines.stage),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onBackground.copy(alpha = SettingsDefaults.SECONDARY_ALPHA),
    )
    if (state.stalled) {
        GlassButton(
            text = stringResource(R.string.linked_devices_history_action),
            onClick = viewModel::onTryNowClicked,
            fillMaxWidth = true,
            size = ButtonSize.Medium,
        )
    }
}

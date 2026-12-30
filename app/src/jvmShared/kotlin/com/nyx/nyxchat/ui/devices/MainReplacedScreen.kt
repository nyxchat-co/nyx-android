package com.nyx.nyxchat.ui.devices

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.InfoModal
import com.nyx.nyxchat.ui.components.LocalModalLook
import com.nyx.nyxchat.ui.components.ScrollingScreenColumn
import com.nyx.nyxchat.ui.components.WindowStatement
import com.nyx.nyxchat.ui.platform.BackHandler
import com.nyx.nyxchat.ui.settings.components.SettingsDefaults
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions

/**
 * Replaces the whole app on a linked device whose main device was replaced, until the user confirms that the change was theirs
 * or unlinks the device. Back does nothing.
 */
@Composable
fun MainReplacedScreen(
    modifier: Modifier = Modifier,
    viewModel: MainReplacedViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    BackHandler(enabled = true) { }

    if (LocalModalLook.current.isWindow) {
        WindowStatement(stringResource(R.string.desktop_phone_changed_title), stringResource(R.string.desktop_phone_changed_message), modifier) {
            FlatButton(
                text = stringResource(R.string.desktop_unlink_computer),
                onClick = viewModel::onUnlinkClicked,
                enabled = !uiState.isLeaving,
                size = ButtonSize.Window,
            )
            GlassButton(
                text = stringResource(R.string.main_replaced_confirm),
                onClick = viewModel::onConfirmClicked,
                enabled = !uiState.isLeaving,
                icon = null,
                size = ButtonSize.Window,
            )
        }
    } else {
        ScrollingScreenColumn(
            modifier = modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .padding(horizontal = Dimensions.contentPaddingHorizontal, vertical = Dimensions.spacingXLarge),
            verticalArrangement = Arrangement.spacedBy(Dimensions.spacingLarge, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = stringResource(R.string.main_replaced_title),
                style = MaterialTheme.typography.displayMedium,
                color = MaterialTheme.colorScheme.onBackground,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(R.string.main_replaced_message),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = SettingsDefaults.SECONDARY_ALPHA),
                textAlign = TextAlign.Center,
            )
            GlassButton(
                text = stringResource(R.string.main_replaced_confirm),
                onClick = viewModel::onConfirmClicked,
                enabled = !uiState.isLeaving,
                icon = null,
                size = ButtonSize.Medium,
            )
            FlatButton(
                text = stringResource(R.string.main_replaced_unlink),
                onClick = viewModel::onUnlinkClicked,
                enabled = !uiState.isLeaving,
                size = ButtonSize.Medium,
            )
        }
    }

    InfoModal(
        isVisible = uiState.confirmingUnlink,
        title = stringResource(R.string.main_replaced_unlink_title),
        message = stringResource(R.string.main_replaced_unlink_message),
        primaryButtonText = stringResource(R.string.main_replaced_unlink_action),
        secondaryButtonText = stringResource(R.string.backup_action_cancel),
        onPrimaryClick = viewModel::onUnlinkConfirmed,
        onSecondaryClick = viewModel::onUnlinkDismissed,
        onDismiss = viewModel::onUnlinkDismissed,
        isError = true,
    )
}

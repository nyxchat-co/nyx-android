package com.nyx.nyxchat.ui.backup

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
 * Replaces the whole app on a phone whose account moved to another one. It has one action: erase
 * Nyx from this phone. Back does nothing.
 */
@Composable
fun SupersededScreen(
    modifier: Modifier = Modifier,
    viewModel: SupersededViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    BackHandler(enabled = true) { }

    if (LocalModalLook.current.isWindow) {
        WindowStatement(
            title = stringResource(R.string.superseded_title),
            text = stringResource(R.string.superseded_message),
            modifier = modifier,
            error = if (uiState.eraseFailed) stringResource(R.string.superseded_erase_failed) else null,
        ) {
            GlassButton(
                text = stringResource(if (uiState.isErasing) R.string.superseded_erasing else R.string.superseded_erase),
                onClick = viewModel::onEraseClicked,
                enabled = !uiState.isErasing,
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
                text = stringResource(R.string.superseded_title),
                style = MaterialTheme.typography.displayMedium,
                color = MaterialTheme.colorScheme.onBackground,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(R.string.superseded_message),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = SettingsDefaults.SECONDARY_ALPHA),
                textAlign = TextAlign.Center,
            )
            if (uiState.eraseFailed) ErrorLine(stringResource(R.string.superseded_erase_failed))
            GlassButton(
                text = stringResource(if (uiState.isErasing) R.string.superseded_erasing else R.string.superseded_erase),
                onClick = viewModel::onEraseClicked,
                enabled = !uiState.isErasing,
                icon = null,
                size = ButtonSize.Medium,
            )
        }
    }

    InfoModal(
        isVisible = uiState.confirming,
        title = stringResource(R.string.superseded_confirm_title),
        message = stringResource(R.string.superseded_confirm_message),
        primaryButtonText = stringResource(R.string.superseded_confirm_action),
        secondaryButtonText = stringResource(R.string.backup_action_cancel),
        onPrimaryClick = viewModel::onEraseConfirmed,
        onSecondaryClick = viewModel::onEraseDismissed,
        onDismiss = viewModel::onEraseDismissed,
        isError = true,
    )
}

package com.nyx.nyxchat.ui.settings.tor

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.components.BottomSheetModal
import com.nyx.nyxchat.ui.components.FloatingActionArea
import com.nyx.nyxchat.ui.components.FloatingBottomAction
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.GlassTextField
import com.nyx.nyxchat.ui.components.NoPersonalizedLearning
import com.nyx.nyxchat.ui.components.ScreenTitle
import com.nyx.nyxchat.ui.components.ScrollTitleBar
import com.nyx.nyxchat.ui.components.TitleFade
import com.nyx.nyxchat.ui.components.rememberGone
import com.nyx.nyxchat.ui.components.rememberTitleFade
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.settings.components.SettingsDefaults
import com.nyx.nyxchat.ui.settings.components.SettingsRow
import com.nyx.nyxchat.ui.settings.components.SettingsSection
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions

/** Settings, Privacy, Privacy level, Advanced: the webtunnel bridge lines and Reset Tor. It shares the view model of the level screen it opens from. */
@Composable
fun TorAdvancedScreen(
    navigationHandler: NavigationHandler,
    viewModel: TorSettingsViewModel,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    TorAdvancedContent(
        state = state,
        onBack = navigationHandler::navigateUp,
        onLinesChanged = viewModel::onLinesChanged,
        onApply = viewModel::onApplyClicked,
        onReset = viewModel::onResetClicked,
        onResetConfirm = viewModel::onResetConfirmed,
        onResetDismiss = viewModel::onResetDismissed,
        modifier = modifier,
    )
}

@Composable
internal fun TorAdvancedContent(
    state: TorSettingsUiState,
    onBack: () -> Unit,
    onLinesChanged: (String) -> Unit,
    onApply: () -> Unit,
    onReset: () -> Unit,
    onResetConfirm: () -> Unit,
    onResetDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val title = stringResource(R.string.settings_advanced_section)
    val scroll = rememberScrollState()
    val fade = rememberTitleFade()
    val titleGone = fade.rememberGone(scroll)
    Scaffold(
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { ScrollTitleBar(title, titleGone, onBack) },
    ) { padding ->
        FloatingBottomAction(
            modifier = Modifier.padding(padding),
            showButton = state.linesDirty,
            button = { buttonModifier ->
                GlassButton(
                    text = stringResource(R.string.tor_apply),
                    onClick = onApply,
                    modifier = buttonModifier,
                    fillMaxWidth = true,
                    enabled = !state.isApplying,
                    icon = null,
                    size = ButtonSize.Large,
                )
            },
        ) {
            AdvancedBody(state = state, title = title, scroll = scroll, fade = fade, onLinesChanged = onLinesChanged, onReset = onReset)
        }
    }

    if (state.showResetConfirm) {
        BottomSheetModal(title = stringResource(R.string.tor_reset_confirm_title), onDismiss = onResetDismiss) {
            ResetTorOptions(onConfirm = onResetConfirm, onCancel = onResetDismiss)
        }
    }
}

@Composable
private fun FloatingActionArea.AdvancedBody(
    state: TorSettingsUiState,
    title: String,
    scroll: ScrollState,
    fade: TitleFade,
    onLinesChanged: (String) -> Unit,
    onReset: () -> Unit,
) {
    Column(modifier = Modifier.verticalScroll(scroll)) {
        ScreenTitle(
            title = title,
            fade = fade,
            hasBack = true,
            modifier = Modifier.padding(horizontal = Dimensions.contentPaddingHorizontal),
        )
        Column(
            modifier = Modifier.padding(horizontal = Dimensions.contentPaddingHorizontal),
            verticalArrangement = Arrangement.spacedBy(Dimensions.spacingMedium),
        ) {
            state.notice?.let { TorNotice(it) }
            BridgeLinesField(
                text = state.webtunnelLines,
                isError = state.linesInvalid,
                onTextChange = onLinesChanged,
                modifier = Modifier.liftedOverButton(),
            )
            SettingsSection(title = stringResource(R.string.tor_reset_section)) {
                SettingsRow(
                    label = stringResource(R.string.tor_reset_title),
                    supportingText = stringResource(R.string.tor_reset_description),
                    onClick = onReset,
                    onClickLabel = stringResource(R.string.tor_reset_title),
                    enabled = !state.isResetting,
                )
            }
            Spacer(modifier = Modifier.height(buttonHeight + Dimensions.spacingXLarge))
        }
    }
}

/**
 * The pasted webtunnel lines: a multiline box, with the reason under it when Apply refused the text.
 * The keyboard is asked to keep the text out of its dictionary, as the whistle's message box does:
 * a bridge address says where the person is blocked.
 */
@Composable
private fun BridgeLinesField(
    text: String,
    isError: Boolean,
    onTextChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val label = stringResource(R.string.tor_bridge_lines_label)
    val description = stringResource(R.string.tor_bridge_lines_description)
    val hint = stringResource(R.string.tor_bridge_lines_hint)
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Text(
            text = description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = SettingsDefaults.SECONDARY_ALPHA),
        )
        NoPersonalizedLearning {
            GlassTextField(
                value = text,
                onValueChange = onTextChange,
                label = hint,
                description = label,
                isError = isError,
                supportingText = if (isError) stringResource(R.string.tor_bridge_lines_error) else null,
                minLines = BRIDGE_MIN_LINES,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None,
                    autoCorrectEnabled = false,
                ),
            )
        }
    }
}

/** Room for a few bridge lines before the field scrolls. */
private const val BRIDGE_MIN_LINES = 4

package com.nyx.nyxchat.ui.window.settings

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.tor.model.TorFailure
import com.nyx.nyxchat.domain.tor.model.TorState
import com.nyx.nyxchat.ui.chat.SystemLineText
import com.nyx.nyxchat.ui.components.BottomSheetModal
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.GlassTextField
import com.nyx.nyxchat.ui.components.NoPersonalizedLearning
import com.nyx.nyxchat.ui.components.glassRing
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.platform.currentLocale
import com.nyx.nyxchat.ui.settings.SettingsUiState
import com.nyx.nyxchat.ui.settings.SettingsViewModel
import com.nyx.nyxchat.ui.settings.tor.LowerOnMainNote
import com.nyx.nyxchat.ui.settings.tor.MaxAnonymityOptions
import com.nyx.nyxchat.ui.settings.tor.ResetTorOptions
import com.nyx.nyxchat.ui.settings.tor.TorSettingsEffects
import com.nyx.nyxchat.ui.settings.tor.TorSettingsUiState
import com.nyx.nyxchat.ui.settings.tor.TorSettingsViewModel
import com.nyx.nyxchat.ui.settings.tor.moveNoteRes
import com.nyx.nyxchat.ui.settings.tor.reasonRes
import com.nyx.nyxchat.ui.settings.tor.statusText
import com.nyx.nyxchat.ui.settings.tor.textRes
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.NyxTheme

private const val TRACK_ALPHA = 0.1f
private const val BRIDGE_MIN_LINES = 4

/** Settings, Privacy: the level, how Tor is doing, and what leaves this computer on its own. */
@Composable
internal fun PrivacyPage(
    state: SettingsUiState,
    viewModel: SettingsViewModel,
    tor: TorSettingsViewModel,
    onAdvanced: () -> Unit,
    back: SettingsBack?,
) {
    val level by tor.uiState.collectAsStateWithLifecycle()
    TorSettingsEffects(level, tor)

    SettingsPage(stringResource(SettingsTopic.PRIVACY.titleRes()), back) {
        TorNoticeLine(level)
        if (level.torForAllAvailable) Levels(level, tor::onPrivacyLevelSelected)
        if (level.chatsMoved < level.chatsTotal) MoveProgress(level)
        Text(stringResource(R.string.tor_settings_when), style = RowDetail, color = NyxTheme.colors.contentSecondary, modifier = Modifier.padding(horizontal = 4.dp))
        if (level.privacyLevel.torForAll) TorCard(level, tor::onUseSnowflakeClicked, onAdvanced)
        if (state.hasContent) {
            SettingsCard {
                SettingsSwitchRow(
                    label = stringResource(R.string.settings_privacy_link_previews),
                    detail = stringResource(R.string.desktop_link_previews_description),
                    checked = state.isLinkPreviewEnabled,
                    onChange = viewModel::onLinkPreviewToggled,
                )
                RowLine()
                val timer = stringResource(R.string.settings_privacy_default_timer)
                SettingsRow(
                    label = timer,
                    detail = stringResource(R.string.settings_privacy_default_timer_description),
                    trailing = {
                        val value = if (state.defaultChatTimerSecs == 0) {
                            stringResource(R.string.chat_timer_option_off)
                        } else {
                            SystemLineText.duration(currentLocale(), state.defaultChatTimerSecs)
                        }
                        // The panel says what a timer does and takes a length of one's own, which a menu would not
                        ValueButton(timer, value) { viewModel.onDefaultChatTimerClicked() }
                    },
                )
            }
        }
    }

    level.pendingLevel?.let { pending ->
        BottomSheetModal(title = stringResource(R.string.max_anonymity_title), onDismiss = tor::onLevelDismissed) {
            MaxAnonymityOptions(entering = pending.maxAnonymity, onConfirm = tor::onLevelConfirmed, onCancel = tor::onLevelDismissed, relink = level.relink)
        }
    }

    if (level.showLowerOnMain) {
        BottomSheetModal(title = stringResource(R.string.privacy_level_title), onDismiss = tor::onLowerOnMainDismissed) {
            LowerOnMainNote(onClose = tor::onLowerOnMainDismissed, message = R.string.desktop_privacy_lower_on_phone)
        }
    }
}

@Composable
private fun TorNoticeLine(state: TorSettingsUiState) {
    val notice = state.notice ?: return
    Text(
        text = stringResource(notice.textRes()),
        style = RowDetail,
        color = NyxTheme.colors.content,
        modifier = Modifier.padding(horizontal = 4.dp).semantics { liveRegion = LiveRegionMode.Polite },
    )
}

@Composable
private fun Levels(state: TorSettingsUiState, onSelect: (PrivacyLevel) -> Unit) {
    SettingsGroup(stringResource(R.string.privacy_level_title)) {
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PrivacyLevel.entries.forEach { level ->
                val (label, detail) = when (level) {
                    PrivacyLevel.STANDARD -> R.string.privacy_level_standard to R.string.desktop_setup_level_standard
                    PrivacyLevel.TOR -> R.string.privacy_level_tor to R.string.desktop_setup_level_medium
                    PrivacyLevel.MAXIMUM -> R.string.privacy_level_maximum to R.string.desktop_setup_level_maximum
                }
                ChoiceCard(
                    label = stringResource(label),
                    detail = stringResource(detail),
                    selected = state.privacyLevel == level,
                    enabled = !state.isSwitchingRoute,
                    onSelect = { onSelect(level) },
                )
            }
        }
    }
}

/** How far the move of the chats onto mailboxes, or back, has got. */
@Composable
private fun MoveProgress(state: TorSettingsUiState) {
    val fraction by animateFloatAsState(targetValue = state.chatsMoved.toFloat() / state.chatsTotal, label = "moveProgress")
    SettingsCard {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 13.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val count = if (state.chatsBack) R.string.max_anonymity_progress_back else R.string.max_anonymity_progress
            Text(stringResource(count, state.chatsMoved, state.chatsTotal), style = RowLabel, color = NyxTheme.colors.content)
            Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(NyxTheme.colors.content.copy(alpha = TRACK_ALPHA))) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(fraction).glassRing(CircleShape))
            }
            Text(stringResource(state.moveNoteRes()), style = RowDetail, color = NyxTheme.colors.contentSecondary)
        }
    }
}

@Composable
private fun TorCard(state: TorSettingsUiState, onUseSnowflake: () -> Unit, onAdvanced: () -> Unit) {
    SettingsCard {
        SettingsRow(
            label = stringResource(R.string.tor_status_label),
            detail = state.reasonRes()?.let { stringResource(it) },
            // A change of state is announced: it comes while the person waits, not from a touch
            modifier = Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            trailing = { Text(state.statusText(), style = RowDetail, color = NyxTheme.colors.contentSecondary) },
        )
        val bridgeFailed = (state.torState as? TorState.Failed)?.reason == TorFailure.BRIDGE
        if ((state.route.unreachable || bridgeFailed) && state.hasSavedLines) {
            RowLine()
            SettingsRow(
                label = stringResource(R.string.tor_bridge_use_snowflake),
                onClick = if (state.isApplying) null else onUseSnowflake,
                trailing = { RowGlyph(NyxIcons.Refresh) },
            )
        }
        RowLine()
        SettingsRow(
            label = stringResource(R.string.settings_advanced_section),
            detail = stringResource(R.string.desktop_advanced_summary),
            onClick = onAdvanced,
            trailing = { RowGlyph(NyxIcons.ChevronRight) },
        )
    }
}

/** Settings, Privacy, Advanced: the webtunnel bridge lines and Reset Tor. */
@Composable
internal fun AdvancedPage(tor: TorSettingsViewModel, back: SettingsBack?) {
    val state by tor.uiState.collectAsStateWithLifecycle()
    SettingsPage(stringResource(R.string.settings_advanced_section), back) {
        TorNoticeLine(state)
        SettingsGroup(stringResource(R.string.tor_bridge_lines_label)) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                // A bridge address says where the person is blocked, so no keyboard learns it
                NoPersonalizedLearning {
                    GlassTextField(
                        value = state.webtunnelLines,
                        onValueChange = tor::onLinesChanged,
                        label = stringResource(R.string.tor_bridge_lines_hint),
                        description = stringResource(R.string.tor_bridge_lines_label),
                        isError = state.linesInvalid,
                        supportingText = if (state.linesInvalid) stringResource(R.string.tor_bridge_lines_error) else null,
                        minLines = BRIDGE_MIN_LINES,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false),
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(R.string.tor_bridge_lines_description),
                        style = RowDetail,
                        color = NyxTheme.colors.contentSecondary,
                        modifier = Modifier.weight(1f).padding(start = 4.dp),
                    )
                    FlatButton(
                        text = stringResource(R.string.tor_apply),
                        onClick = tor::onApplyClicked,
                        size = ButtonSize.Window,
                        enabled = state.linesDirty && !state.isApplying,
                    )
                }
            }
        }
        SettingsGroup(stringResource(R.string.tor_reset_section)) {
            SettingsCard {
                SettingsRow(
                    label = stringResource(R.string.tor_reset_title),
                    detail = stringResource(R.string.desktop_tor_reset_description),
                    onClick = if (state.isResetting) null else tor::onResetClicked,
                    trailing = { RowGlyph(NyxIcons.Refresh) },
                )
            }
        }
    }

    if (state.showResetConfirm) {
        BottomSheetModal(title = stringResource(R.string.tor_reset_confirm_title), onDismiss = tor::onResetDismissed) {
            ResetTorOptions(onConfirm = tor::onResetConfirmed, onCancel = tor::onResetDismissed, message = R.string.desktop_tor_reset_confirm)
        }
    }
}

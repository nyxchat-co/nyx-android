package com.nyx.nyxchat.ui.settings.tor

import androidx.annotation.StringRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.devices.RelinkNeed
import com.nyx.nyxchat.domain.push.model.GooglePush
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.tor.model.TorFailure
import com.nyx.nyxchat.domain.tor.model.TorState
import com.nyx.nyxchat.domain.tor.model.TorVia
import com.nyx.nyxchat.ui.backup.BackupScaffold
import com.nyx.nyxchat.ui.components.BottomSheetModal
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.LocalModalLook
import com.nyx.nyxchat.ui.components.glassRing
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.platform.openBatterySettings
import com.nyx.nyxchat.ui.privacylevel.descriptionRes
import com.nyx.nyxchat.ui.security.PinStepUpHost
import com.nyx.nyxchat.ui.settings.components.ChoiceRow
import com.nyx.nyxchat.ui.settings.components.SettingsCard
import com.nyx.nyxchat.ui.settings.components.SettingsDefaults
import com.nyx.nyxchat.ui.settings.components.SettingsRow
import com.nyx.nyxchat.ui.settings.components.SettingsSection
import com.nyx.nyxchat.ui.storage.UsageLine
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.utils.rememberPlatformContext
import kotlinx.coroutines.delay

/** Settings, Privacy, Privacy level: the level selector, and and, at Medium and Maximum, the way into Advanced. */
@Composable
fun TorSettingsScreen(
    navigationHandler: NavigationHandler,
    onAdvancedClick: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: TorSettingsViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    TorSettingsEffects(state, viewModel)

    TorSettingsContent(
        state = state,
        onBack = navigationHandler::navigateUp,
        onUseSnowflake = viewModel::onUseSnowflakeClicked,
        onPrivacyLevelSelected = viewModel::onPrivacyLevelSelected,
        onLevelConfirm = viewModel::onLevelConfirmed,
        onLevelDismiss = viewModel::onLevelDismissed,
        onLowerOnMainDismiss = viewModel::onLowerOnMainDismissed,
        onAdvancedClick = onAdvancedClick,
        modifier = modifier,
    )
}

/** What the level screen does while it is up, whatever draws it. */
@Composable
internal fun TorSettingsEffects(state: TorSettingsUiState, viewModel: TorSettingsViewModel) {
    PinStepUpHost(viewModel.stepUp)
    val context = rememberPlatformContext()

    LaunchedEffect(state.batteryPromptPending) {
        if (!state.batteryPromptPending) return@LaunchedEffect
        openBatterySettings(context)
        viewModel.onBatteryPromptShown()
    }

    LaunchedEffect(Unit) {
        while (true) {
            delay(PROGRESS_EVERY_MS)
            viewModel.refreshProgress()
        }
    }
}

@Composable
internal fun TorSettingsContent(
    state: TorSettingsUiState,
    onBack: () -> Unit,
    onUseSnowflake: () -> Unit,
    onPrivacyLevelSelected: (PrivacyLevel) -> Unit,
    onAdvancedClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLevelConfirm: () -> Unit = {},
    onLevelDismiss: () -> Unit = {},
    onLowerOnMainDismiss: () -> Unit = {},
) {
    BackupScaffold(
        modifier = modifier,
        title = stringResource(R.string.tor_settings_title),
        subtitle = stringResource(R.string.tor_settings_subtitle),
        onBack = onBack,
    ) {
        state.notice?.let { TorNotice(it) }

        if (state.torForAllAvailable) {
            PrivacyLevelSection(state = state, onSelected = onPrivacyLevelSelected)
        }

        if (state.chatsMoved < state.chatsTotal) MoveProgressCard(state)

        Text(
            text = stringResource(R.string.tor_settings_when),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = SettingsDefaults.SECONDARY_ALPHA),
        )

        if (state.privacyLevel.torForAll) StatusSection(state, onUseSnowflake)

        if (state.privacyLevel.torForAll) AdvancedRow(onClick = onAdvancedClick)
    }

    state.pendingLevel?.let { level ->
        BottomSheetModal(title = stringResource(R.string.max_anonymity_title), onDismiss = onLevelDismiss) {
            MaxAnonymityOptions(entering = level.maxAnonymity, onConfirm = onLevelConfirm, onCancel = onLevelDismiss, relink = state.relink)
        }
    }

    if (state.showLowerOnMain) {
        BottomSheetModal(title = stringResource(R.string.privacy_level_title), onDismiss = onLowerOnMainDismiss) {
            LowerOnMainNote(onClose = onLowerOnMainDismiss)
        }
    }
}

/** The three levels as one single choice, each with what it gains and what it gives up. */
@Composable
private fun PrivacyLevelSection(state: TorSettingsUiState, onSelected: (PrivacyLevel) -> Unit) {
    SettingsSection(title = stringResource(R.string.privacy_level_title)) {
        Column(modifier = Modifier.selectableGroup()) {
            PrivacyLevel.entries.forEach { level ->
                ChoiceRow(
                    label = stringResource(level.labelRes()),
                    description = stringResource(level.descriptionRes(state.googlePush)),
                    selected = state.privacyLevel == level,
                    enabled = !state.isSwitchingRoute,
                    onSelect = { onSelected(level) },
                )
                val googlePush = state.googlePush
                if (level == PrivacyLevel.TOR && !state.distributorInstalled && googlePush != null) {
                    Text(
                        text = stringResource(if (googlePush == GooglePush.AVAILABLE) R.string.push_no_distributor_hint else R.string.push_no_distributor_hint_own_connection),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = SettingsDefaults.SUPPORTING_ALPHA),
                        modifier = Modifier.padding(horizontal = Dimensions.settingsRowHorizontalPadding, vertical = Dimensions.settingsRowVerticalPadding),
                    )
                }
            }
        }
    }
}

/**
 * How far the move of the existing chats has got, onto mailboxes or back to the main account, until every chat moved: the count, a line filled with the
 * share moved, and why the rest has not moved yet, either a contact who has not answered or the moves still to come. The chats
 * that are tried on without an answer get a line that says nothing of their contacts.
 */
@Composable
private fun MoveProgressCard(state: TorSettingsUiState) {
    val fraction by animateFloatAsState(targetValue = state.chatsMoved.toFloat() / state.chatsTotal, label = "moveProgress")
    SettingsCard {
        Column(
            modifier = Modifier
                .padding(horizontal = Dimensions.settingsRowHorizontalPadding, vertical = Dimensions.settingsRowVerticalPadding)
                .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            verticalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
        ) {
            Text(
                text = stringResource(if (state.chatsBack) R.string.max_anonymity_progress_back else R.string.max_anonymity_progress, state.chatsMoved, state.chatsTotal),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(Dimensions.settingsProgressTrackHeight)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.onSurface.copy(alpha = SettingsDefaults.BORDER_ALPHA)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(fraction)
                        .glassRing(CircleShape),
                )
            }
            Text(
                text = stringResource(state.moveNoteRes()),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = SettingsDefaults.SUPPORTING_ALPHA),
            )
        }
    }
}

/** Why the chats that have not moved yet are still to move. */
internal fun TorSettingsUiState.moveNoteRes(): Int = when {
    chatsWaiting > 0 -> R.string.max_anonymity_progress_waiting
    chatsQuiet -> R.string.max_anonymity_progress_quiet
    chatsBack -> R.string.max_anonymity_progress_back_next
    else -> R.string.max_anonymity_progress_next
}

/** The way into the bridges and Reset Tor, at Medium and Maximum. */
@Composable
private fun AdvancedRow(onClick: () -> Unit) {
    SettingsCard {
        SettingsRow(
            label = stringResource(R.string.settings_advanced_section),
            onClick = onClick,
            onClickLabel = stringResource(R.string.settings_advanced_section),
        )
    }
}

/** What maximum anonymity costs when it is entered, what leaving it does, and the two ways out of the sheet that asks. */
@Composable
internal fun MaxAnonymityOptions(
    entering: Boolean,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    relink: RelinkNeed = RelinkNeed(),
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = Dimensions.spacingSmall),
        verticalArrangement = Arrangement.spacedBy(Dimensions.spacingMedium),
    ) {
        Column(
            modifier = Modifier.padding(bottom = Dimensions.sectionGap - Dimensions.spacingMedium),
            verticalArrangement = Arrangement.spacedBy(Dimensions.paragraphGap),
        ) {
            // First, since it is what is lost
            if (entering) {
                val unlinked = when {
                    relink.devices.isNotEmpty() -> stringResource(R.string.max_anonymity_relink_devices, relink.devices.joinToString { it.name })
                    relink.thisDevice -> stringResource(R.string.max_anonymity_relink_this)
                    else -> null
                }
                unlinked?.let { Text(text = it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface) }
            }
            val lines = if (entering) {
                listOf(
                    // How often a phone looks for messages says nothing about a computer
                    if (LocalModalLook.current.isWindow) R.string.desktop_maximum_slow else R.string.max_anonymity_cost_slow,
                    R.string.max_anonymity_cost_calls,
                    R.string.max_anonymity_cost_battery,
                    // A linked device moves no chats, and loses the ones the main device moves until they are asked for
                    if (relink.asksByChat) R.string.max_anonymity_cost_existing_linked else R.string.max_anonymity_cost_existing,
                    R.string.max_anonymity_cost_timing,
                )
            } else {
                listOf(R.string.max_anonymity_off_note)
            }
            lines.forEach { line ->
                Text(
                    text = stringResource(line),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = SettingsDefaults.SECONDARY_ALPHA),
                )
            }
        }
        GlassButton(
            text = stringResource(if (entering) R.string.max_anonymity_turn_on else R.string.tor_for_all_turn_off),
            onClick = onConfirm,
            fillMaxWidth = true,
            icon = null,
            size = ButtonSize.Medium,
        )
        FlatButton(
            text = stringResource(R.string.max_anonymity_cancel),
            onClick = onCancel,
            fillMaxWidth = true,
            size = ButtonSize.Medium,
        )
    }
}

/** Why a linked device cannot take the level it picked, and the way out of the sheet. */
@Composable
internal fun LowerOnMainNote(
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    // A computer's main device is a phone
    @StringRes message: Int = R.string.privacy_lower_on_main,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = Dimensions.spacingSmall),
        verticalArrangement = Arrangement.spacedBy(Dimensions.spacingMedium),
    ) {
        Text(
            text = stringResource(message),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = SettingsDefaults.SECONDARY_ALPHA),
            modifier = Modifier.padding(bottom = Dimensions.sectionGap - Dimensions.spacingMedium),
        )
        GlassButton(
            text = stringResource(R.string.button_close),
            onClick = onClose,
            fillMaxWidth = true,
            icon = null,
            size = ButtonSize.Medium,
        )
    }
}

/** What the reset does, and the two ways out of the sheet that asks for it. */
@Composable
internal fun ResetTorOptions(
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    // What the reset deletes is named for the device it runs on
    @StringRes message: Int = R.string.tor_reset_confirm_message,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = Dimensions.spacingSmall),
        verticalArrangement = Arrangement.spacedBy(Dimensions.spacingMedium),
    ) {
        Text(
            text = stringResource(message),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = SettingsDefaults.SECONDARY_ALPHA),
            modifier = Modifier.padding(bottom = Dimensions.sectionGap - Dimensions.spacingMedium),
        )
        GlassButton(
            text = stringResource(R.string.tor_reset_confirm),
            onClick = onConfirm,
            fillMaxWidth = true,
            icon = null,
            size = ButtonSize.Medium,
        )
        FlatButton(
            text = stringResource(R.string.tor_reset_cancel),
            onClick = onCancel,
            fillMaxWidth = true,
            size = ButtonSize.Medium,
        )
    }
}

@Composable
private fun StatusSection(state: TorSettingsUiState, onUseSnowflake: () -> Unit) {
    val reason = state.reasonRes()
    SettingsSection(title = stringResource(R.string.tor_status_title)) {
        // A change of state is announced: it comes while the person waits, not from a touch
        Column(modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
            UsageLine(label = stringResource(R.string.tor_status_label), size = state.statusText())
            if (reason != null) {
                Text(
                    text = stringResource(reason),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = SettingsDefaults.SUPPORTING_ALPHA),
                    modifier = Modifier.padding(horizontal = Dimensions.settingsRowHorizontalPadding, vertical = Dimensions.spacingSmall),
                )
            }
        }
        if ((state.route.unreachable || (state.torState as? TorState.Failed)?.reason == TorFailure.BRIDGE) && state.hasSavedLines) {
            FlatButton(
                text = stringResource(R.string.tor_bridge_use_snowflake),
                onClick = onUseSnowflake,
                fillMaxWidth = true,
                enabled = !state.isApplying,
                size = ButtonSize.Medium,
            )
        }
    }
}

@Composable
internal fun TorSettingsUiState.statusText(): String {
    val via = route.via
    return when (val tor = torState) {
        TorState.Off -> stringResource(R.string.tor_status_off)
        is TorState.Connecting -> stringResource(
            when (via) {
                TorVia.DIRECT -> R.string.tor_status_connecting
                TorVia.SNOWFLAKE -> R.string.tor_status_connecting_snowflake
                TorVia.WEBTUNNEL -> R.string.tor_status_connecting_webtunnel
            },
            tor.percent,
        )
        TorState.Connected -> stringResource(
            when (via) {
                TorVia.DIRECT -> R.string.tor_status_connected
                TorVia.SNOWFLAKE -> R.string.tor_status_connected_snowflake_auto
                TorVia.WEBTUNNEL -> R.string.tor_status_connected_webtunnel_auto
            },
        )
        is TorState.Failed -> stringResource(R.string.tor_status_failed)
    }
}

/** The line under the status while Tor is not connected: the first reason that applies, or none. */
internal fun TorSettingsUiState.reasonRes(): Int? {
    val failure = (torState as? TorState.Failed)?.reason
    return when {
        torState == TorState.Off || torState == TorState.Connected -> null
        route.offline -> R.string.tor_failure_offline
        failure == TorFailure.CLOCK_SKEWED -> R.string.tor_failure_clock
        failure == TorFailure.UNAVAILABLE -> R.string.tor_failure_unavailable
        failure == TorFailure.BRIDGE -> R.string.tor_failure_bridge
        route.unreachable -> if (hasSavedLines) R.string.tor_failure_unreachable_webtunnel else R.string.tor_failure_unreachable_snowflake
        failure == TorFailure.BLOCKED && route.via == TorVia.DIRECT -> R.string.tor_failure_blocked
        failure != null -> R.string.tor_failure_other
        else -> null
    }
}

private fun PrivacyLevel.labelRes(): Int = when (this) {
    PrivacyLevel.STANDARD -> R.string.privacy_level_standard
    PrivacyLevel.TOR -> R.string.privacy_level_tor
    PrivacyLevel.MAXIMUM -> R.string.privacy_level_maximum
}

@Composable
internal fun TorNotice(notice: TorSettingsNotice, modifier: Modifier = Modifier) {
    val good = notice == TorSettingsNotice.RESET || notice == TorSettingsNotice.LINES_SAVED || notice == TorSettingsNotice.LINES_REMOVED
    Text(
        text = stringResource(notice.textRes()),
        style = MaterialTheme.typography.bodyMedium,
        color = if (good) MaterialTheme.colorScheme.onBackground else MaterialTheme.colorScheme.error,
        modifier = modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite },
    )
}

internal fun TorSettingsNotice.textRes(): Int = when (this) {
    TorSettingsNotice.LINES_SAVED -> R.string.tor_notice_applied
    TorSettingsNotice.LINES_REMOVED -> R.string.tor_notice_lines_removed
    TorSettingsNotice.RESET -> R.string.tor_notice_reset
    TorSettingsNotice.FAILED -> R.string.tor_notice_failed
    TorSettingsNotice.ROUTE_NOT_CHANGED -> R.string.tor_for_all_not_changed
    TorSettingsNotice.ROUTE_NOT_SAVED -> R.string.tor_for_all_not_saved
}

/** How often the screen reads the move's progress again while it is at Maximum: as often as the move itself looks for answers. */
private const val PROGRESS_EVERY_MS = 15_000L

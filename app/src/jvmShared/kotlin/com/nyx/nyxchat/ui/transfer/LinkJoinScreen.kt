package com.nyx.nyxchat.ui.transfer

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.devices.HistoryState
import com.nyx.nyxchat.domain.devices.JoinProblem
import com.nyx.nyxchat.domain.devices.JoinStep
import com.nyx.nyxchat.domain.devices.LinkRefusal
import com.nyx.nyxchat.ui.backup.BackupScaffold
import com.nyx.nyxchat.ui.backup.ErrorLine
import com.nyx.nyxchat.ui.backup.KeepScreenOn
import com.nyx.nyxchat.ui.backup.ProgressPanel
import com.nyx.nyxchat.ui.common.toImageBitmap
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.platform.BackHandler
import com.nyx.nyxchat.ui.settings.components.SettingsDefaults
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.NyxTheme

/** The steps with no way back: the account is on its way in, is here and waits for its messages, or is being taken back. */
private val BUSY = setOf(JoinStep.RECEIVING, JoinStep.IMPORTING, JoinStep.MINTING, JoinStep.DONE, JoinStep.STARTING_OVER)

/** Onboarding, after the PIN: "This is a linked device". Shows the code the main device scans, then the waiting states. */
@Composable
fun LinkJoinScreen(
    navigationHandler: NavigationHandler,
    modifier: Modifier = Modifier,
    viewModel: LinkJoinViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val busy = state.step in BUSY
    val waiting = state.history?.stalled == true
    val problem = state.problem

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event -> navigationHandler.navigateAndClearStack(event.route) }
    }
    LifecycleStartEffect(viewModel) {
        viewModel.onShown(true)
        onStopOrDispose { viewModel.onShown(false) }
    }
    // The main device can be away for hours, and the messages come without this screen too
    KeepScreenOn(enabled = !waiting)
    // Once the account is arriving, Back does nothing: leaving would abandon a half-filed account
    BackHandler(enabled = !busy, onBack = viewModel::onCancelClicked)
    BackHandler(enabled = busy) { }

    BackupScaffold(
        modifier = modifier,
        title = stringResource(R.string.link_join_title),
        subtitle = if (state.step == JoinStep.SHOWING_CODE) stringResource(R.string.link_join_scan_hint) else null,
        onBack = if (busy) null else viewModel::onCancelClicked,
    ) {
        if (state.startedOver && !busy && !state.codeFailed && problem == null) ErrorLine(stringResource(R.string.link_join_unfinished_scan))
        when {
            state.codeFailed -> {
                ErrorLine(stringResource(R.string.link_join_code_failed))
                GlassButton(text = stringResource(R.string.link_join_try_again), onClick = viewModel::showCode, fillMaxWidth = true, size = ButtonSize.Medium)
            }

            problem != null -> {
                ErrorLine(stringResource(problem.messageRes()))
                GlassButton(text = stringResource(R.string.link_join_try_again), onClick = viewModel::showCode, fillMaxWidth = true, size = ButtonSize.Medium)
            }

            state.step == JoinStep.REFUSED -> {
                ErrorLine(stringResource(state.refusal.joinMessageRes()))
                GlassButton(text = stringResource(R.string.link_join_try_again), onClick = viewModel::showCode, fillMaxWidth = true, size = ButtonSize.Medium)
            }

            state.step == JoinStep.PAIRED -> ProgressPanel(stringResource(R.string.link_join_waiting_main))

            state.step == JoinStep.RECEIVING -> ProgressPanel(stringResource(R.string.link_join_receiving))

            state.step == JoinStep.IMPORTING -> ProgressPanel(stringResource(R.string.link_join_importing))

            state.step == JoinStep.MINTING -> ProgressPanel(stringResource(R.string.link_join_minting))

            state.step == JoinStep.DONE -> {
                val lines = linkedHistoryLines(state.history)
                if (state.history?.isLeftToPerson == true) ErrorLine(stringResource(lines.stage)) else ProgressPanel(stringResource(lines.stage))
                lines.hint?.let { hint ->
                    Text(
                        text = stringResource(hint),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onBackground.copy(alpha = SettingsDefaults.SECONDARY_ALPHA),
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
                if (state.history?.isLeftToPerson == true) {
                    GlassButton(text = stringResource(R.string.link_join_try_again), onClick = viewModel::onMessagesClicked, fillMaxWidth = true, size = ButtonSize.Medium)
                }
                if (state.canGoOn) {
                    FlatButton(text = stringResource(R.string.linked_history_later), onClick = viewModel::onLaterClicked, fillMaxWidth = true, size = ButtonSize.Medium)
                }
            }

            state.step == JoinStep.STARTING_OVER -> ProgressPanel(stringResource(R.string.link_join_starting_over))

            else -> {
                state.qr?.let { bitmap ->
                    Image(
                        bitmap = remember(bitmap) { bitmap.toImageBitmap() },
                        contentDescription = stringResource(R.string.link_join_qr_content_desc),
                        modifier = Modifier
                            .align(Alignment.CenterHorizontally)
                            .widthIn(max = Dimensions.qrSquareMaxWidth)
                            .fillMaxWidth()
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(Dimensions.qrSquareCornerRadius))
                            .background(NyxTheme.colors.paper)
                            .padding(Dimensions.spacingSmall),
                        filterQuality = FilterQuality.None,
                    )
                } ?: ProgressPanel(stringResource(R.string.link_join_waiting_main))
                Text(
                    text = stringResource(R.string.link_join_waiting_main),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = SettingsDefaults.SECONDARY_ALPHA),
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                )
            }
        }
        if (state.step.arriving) {
            Text(
                text = stringResource(R.string.link_join_keep_open),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = SettingsDefaults.SECONDARY_ALPHA),
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )
        }
        if (!busy) {
            FlatButton(text = stringResource(R.string.backup_action_cancel), onClick = viewModel::onCancelClicked, fillMaxWidth = true, size = ButtonSize.Medium)
        }
    }
}

/** What the last stage of a join waits for, and what the person can do about it. */
internal data class HistoryLines(val stage: Int, val hint: Int?)

internal fun linkedHistoryLines(history: HistoryState?): HistoryLines = when (history) {
    null, HistoryState.TRYING, HistoryState.ASKING, HistoryState.WAITING -> HistoryLines(R.string.linked_history_waiting, R.string.linked_history_open)
    HistoryState.UNREACHABLE, HistoryState.BLOCKED -> HistoryLines(R.string.linked_history_unreachable, R.string.linked_history_hint)
    HistoryState.ON_TAP, HistoryState.UNSURE -> HistoryLines(R.string.linked_history_still_there, R.string.linked_history_hint)
    HistoryState.FAILED -> HistoryLines(R.string.linked_history_failed, R.string.linked_history_open)
    HistoryState.NO_SPACE -> HistoryLines(R.string.linked_history_failed, R.string.backup_error_no_space)
    HistoryState.RECEIVING, HistoryState.SETTLED -> HistoryLines(R.string.linked_history_receiving, null)
}

private fun JoinProblem.messageRes(): Int = when (this) {
    JoinProblem.OUTDATED -> R.string.link_join_outdated
    JoinProblem.NO_SPACE -> R.string.backup_error_no_space
}

/** What the main device's refusal means for the device that showed the code. */
internal fun LinkRefusal?.joinMessageRes(): Int = when (this) {
    LinkRefusal.NO_SUBSCRIPTION -> R.string.link_join_refused_no_subscription
    LinkRefusal.LEVEL_BELOW -> R.string.link_join_refused_level
    LinkRefusal.LIMIT -> R.string.link_join_refused_limit
    LinkRefusal.ALREADY_LINKED -> R.string.linked_devices_refusal_already
    LinkRefusal.NOT_MAIN, null -> R.string.linked_devices_refusal_not_main
}

package com.nyx.nyxchat.ui.setup

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.devices.HistoryState
import com.nyx.nyxchat.domain.devices.JoinProblem
import com.nyx.nyxchat.domain.devices.JoinStep
import com.nyx.nyxchat.domain.devices.LinkRefusal
import com.nyx.nyxchat.ui.common.toImageBitmap
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.transfer.LinkJoinUiState
import com.nyx.nyxchat.ui.transfer.LinkJoinViewModel

private val CodeSide = 328.dp
private val CodeShape = RoundedCornerShape(16.dp)
private const val EDGE_ALPHA = 0.3f
private val isMac = System.getProperty("os.name").startsWith("Mac")
private const val FILL_ALPHA = 0.05f

/** Setup on a computer: the code the phone scans, then the account on its way, or why it does not come. */
@Composable
fun LinkWindow(navigationHandler: NavigationHandler, viewModel: LinkJoinViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(viewModel) {
        viewModel.events.collect { event -> navigationHandler.navigateAndClearStack(event.route) }
    }
    LifecycleStartEffect(viewModel) {
        viewModel.onShown(true)
        onStopOrDispose { viewModel.onShown(false) }
    }
    LinkWindowContent(state, onRetry = viewModel::showCode, onChangeLevel = viewModel::onChangeLevelClicked, onCancel = viewModel::onCancelClicked, onMessages = viewModel::onMessagesClicked, onLater = viewModel::onLaterClicked)
}

@Composable
fun LinkWindowContent(state: LinkJoinUiState, onRetry: () -> Unit, onChangeLevel: () -> Unit, onCancel: () -> Unit, onMessages: () -> Unit, onLater: () -> Unit) {
    when (state.step) {
        JoinStep.IDLE, JoinStep.SHOWING_CODE, JoinStep.FAILED -> when (state.problem) {
            JoinProblem.OUTDATED -> UnlinkedStep(R.string.desktop_setup_outdated, onRetry, onCancel)
            JoinProblem.NO_SPACE -> UnlinkedStep(R.string.desktop_setup_no_space, onRetry, onCancel)
            null -> CodeStep(state, onRetry, onCancel)
        }
        // Until the account starts to arrive the phone may still give up, so the way out stays
        JoinStep.PAIRED -> ArrivingStep(current = 0) { CancelButton(onCancel) }
        JoinStep.RECEIVING -> ArrivingStep(current = 0)
        JoinStep.IMPORTING -> ArrivingStep(current = 1)
        JoinStep.MINTING -> ArrivingStep(current = 2)
        JoinStep.DONE -> ArrivingStep(current = 3, last = desktopHistoryLines(state.history), onRetry = onMessages.takeIf { state.history?.isLeftToPerson == true }) {
            if (state.canGoOn) SetupTextButton(stringResource(R.string.linked_history_later), onLater)
        }
        JoinStep.REFUSED -> RefusedStep(state.refusal, onRetry, onChangeLevel, onCancel)
        JoinStep.STARTING_OVER -> StartingOverStep()
    }
}

@Composable
private fun CodeStep(state: LinkJoinUiState, onRetry: () -> Unit, onCancel: () -> Unit) {
    SetupFrame(gutter = 32.dp, footer = { CancelButton(onCancel) }) {
        Row(horizontalArrangement = Arrangement.spacedBy(36.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(24.dp)) {
                SetupTitle(stringResource(R.string.desktop_setup_link_title))
                if (state.startedOver && !state.codeFailed) {
                    Text(
                        text = stringResource(R.string.link_join_unfinished_scan),
                        style = SetupBody,
                        color = NyxTheme.colors.errorTextSoft,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Instruction("1", stringResource(R.string.desktop_setup_step_open))
                    Instruction("2", stringResource(R.string.desktop_setup_step_settings))
                    Instruction("3", stringResource(R.string.desktop_setup_step_scan))
                }
                Row(
                    modifier = Modifier.height(20.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (!state.codeFailed) {
                        SetupSpinner(16.dp)
                        Text(
                            text = stringResource(if (state.qr == null) R.string.desktop_setup_making else R.string.desktop_setup_waiting),
                            style = SetupCaption,
                            color = NyxTheme.colors.contentSecondary,
                        )
                    }
                }
            }
            CodeCard(state, onRetry)
        }
    }
}

@Composable
private fun Instruction(number: String, text: String) {
    val style = SetupBody.copy(lineHeight = 21.sp)
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(text = number, style = style.copy(fontWeight = FontWeight.SemiBold), color = NyxTheme.colors.content, modifier = Modifier.width(12.dp))
        Text(text = text, style = style, color = NyxTheme.colors.content)
    }
}

@Composable
private fun CodeCard(state: LinkJoinUiState, onRetry: () -> Unit) {
    val colors = NyxTheme.colors
    val code = state.qr.takeIf { !state.codeFailed }
    if (code != null) {
        Image(
            bitmap = remember(code) { code.toImageBitmap() },
            contentDescription = stringResource(R.string.link_join_qr_content_desc),
            modifier = Modifier.size(CodeSide).background(colors.paper, CodeShape).padding(13.dp),
            filterQuality = FilterQuality.None,
        )
        return
    }
    Box(
        modifier = Modifier
            .size(CodeSide)
            .background(colors.content.copy(alpha = FILL_ALPHA), CodeShape)
            .border(1.dp, colors.content.copy(alpha = EDGE_ALPHA), CodeShape),
        contentAlignment = Alignment.Center,
    ) {
        if (state.codeFailed) {
            Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(20.dp)) {
                Text(
                    text = stringResource(R.string.link_join_code_failed),
                    style = SetupBody,
                    color = colors.errorTextSoft,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                GlassButton(text = stringResource(R.string.link_join_try_again), onClick = onRetry, size = ButtonSize.Window, icon = null)
            }
        } else {
            SetupSpinner(32.dp)
        }
    }
}

/** The text of the last stage, and what the person can do meanwhile. */
internal data class DesktopHistoryLines(val stage: Int, val hint: Int)

private val Arriving = DesktopHistoryLines(R.string.linked_history_receiving, R.string.desktop_setup_arriving_hint)

/** A dial the system refuses at once is its Local Network setting only [onMac]: elsewhere it is a phone that is not on the network. */
internal fun desktopHistoryLines(history: HistoryState?, onMac: Boolean = isMac): DesktopHistoryLines = when (history) {
    null, HistoryState.TRYING, HistoryState.ASKING, HistoryState.WAITING -> DesktopHistoryLines(R.string.desktop_history_waiting, R.string.desktop_history_open)
    HistoryState.BLOCKED if onMac -> DesktopHistoryLines(R.string.desktop_history_blocked, R.string.desktop_history_blocked_hint)
    HistoryState.UNREACHABLE, HistoryState.BLOCKED -> DesktopHistoryLines(R.string.desktop_history_unreachable, networkHint(onMac))
    HistoryState.ON_TAP, HistoryState.UNSURE -> DesktopHistoryLines(R.string.desktop_history_still_there, networkHint(onMac))
    HistoryState.FAILED -> DesktopHistoryLines(R.string.linked_history_failed, R.string.desktop_history_open)
    HistoryState.NO_SPACE -> DesktopHistoryLines(R.string.linked_history_failed, R.string.desktop_setup_no_space)
    HistoryState.RECEIVING, HistoryState.SETTLED -> Arriving
}

private fun networkHint(onMac: Boolean) = if (onMac) R.string.desktop_history_hint_mac else R.string.desktop_history_hint

/**
 * The stages of the account on its way; those before [current] are done. [last] is the one the messages come in, and with [onRetry]
 * nothing goes on until the person asks for it. [footer] is the way out.
 */
@Composable
private fun ArrivingStep(current: Int, last: DesktopHistoryLines = Arriving, onRetry: (() -> Unit)? = null, footer: @Composable () -> Unit = {}) {
    val stages = listOf(R.string.desktop_setup_receiving, R.string.link_join_importing, R.string.desktop_setup_preparing, last.stage)
    SetupFrame(footer = { footer() }) {
        MiddleColumn {
            SetupHeading(stringResource(R.string.desktop_setup_arriving_title), stringResource(last.hint), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                stages.forEachIndexed { index, stage -> Stage(stringResource(stage), done = index < current, running = index == current, resting = onRetry != null) }
            }
            if (onRetry != null) GlassButton(text = stringResource(R.string.link_join_try_again), onClick = onRetry, size = ButtonSize.Window, icon = null)
        }
    }
}

@Composable
private fun Stage(text: String, done: Boolean, running: Boolean, resting: Boolean) {
    val colors = NyxTheme.colors
    Row(
        modifier = if (running) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
            when {
                done -> NyxIcon(glyph = NyxIcons.Check, contentDescription = null, tint = colors.content, modifier = Modifier.fillMaxSize())
                running && !resting -> SetupSpinner(20.dp)
            }
        }
        Text(
            text = text,
            style = if (running) SetupBody.copy(fontWeight = FontWeight.SemiBold) else SetupBody,
            color = if (running) colors.content else colors.contentSecondary,
        )
    }
}

@Composable
private fun RefusedStep(refusal: LinkRefusal?, onRetry: () -> Unit, onChangeLevel: () -> Unit, onCancel: () -> Unit) {
    val again = R.string.link_join_try_again
    when (refusal) {
        LinkRefusal.NO_SUBSCRIPTION -> ProblemStep(R.string.desktop_setup_no_subscription_title, R.string.desktop_setup_no_subscription, again, onRetry, onCancel)
        LinkRefusal.LEVEL_BELOW -> ProblemStep(R.string.desktop_setup_level_below_title, R.string.desktop_setup_level_below, R.string.desktop_setup_change_level, onChangeLevel, onCancel)
        LinkRefusal.LIMIT -> ProblemStep(R.string.desktop_setup_limit_title, R.string.desktop_setup_limit, again, onRetry, onCancel)
        LinkRefusal.ALREADY_LINKED -> UnlinkedStep(R.string.linked_devices_refusal_already, onRetry, onCancel)
        LinkRefusal.NOT_MAIN, null -> UnlinkedStep(R.string.linked_devices_refusal_not_main, onRetry, onCancel)
    }
}

@Composable
private fun UnlinkedStep(text: Int, onRetry: () -> Unit, onCancel: () -> Unit) = ProblemStep(R.string.desktop_setup_refused_title, text, R.string.link_join_try_again, onRetry, onCancel)

@Composable
private fun ProblemStep(title: Int, text: Int, action: Int, onAction: () -> Unit, onCancel: () -> Unit) {
    SetupFrame(footer = { CancelButton(onCancel) }) {
        MiddleColumn {
            SetupHeading(stringResource(title), stringResource(text), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            GlassButton(text = stringResource(action), onClick = onAction, size = ButtonSize.Window, icon = null)
        }
    }
}

@Composable
private fun StartingOverStep() {
    SetupFrame(footer = { }) {
        MiddleColumn {
            Text(
                text = stringResource(R.string.link_join_starting_over),
                style = SetupBody,
                color = NyxTheme.colors.content,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            SetupSpinner(32.dp)
        }
    }
}

@Composable
private fun MiddleColumn(content: @Composable ColumnScope.() -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(32.dp), content = content)
}

@Composable
private fun CancelButton(onCancel: () -> Unit) = SetupTextButton(stringResource(R.string.backup_action_cancel), onCancel)

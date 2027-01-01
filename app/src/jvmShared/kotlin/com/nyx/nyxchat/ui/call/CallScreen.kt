package com.nyx.nyxchat.ui.call

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.call.CallControls
import com.nyx.nyxchat.domain.call.CallEvent
import com.nyx.nyxchat.domain.call.CallQuality
import com.nyx.nyxchat.domain.call.model.AnswerIntent
import com.nyx.nyxchat.domain.call.model.CallDirection
import com.nyx.nyxchat.domain.call.model.CallFailure
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallOutcome
import com.nyx.nyxchat.domain.call.model.CallPhase
import com.nyx.nyxchat.domain.call.model.CallPresentation
import com.nyx.nyxchat.domain.call.model.CallState
import com.nyx.nyxchat.domain.model.AvatarRef
import com.nyx.nyxchat.ui.backup.KeepScreenOn
import com.nyx.nyxchat.ui.components.rememberMotionReduced
import com.nyx.nyxchat.ui.login.LogInViewModel
import com.nyx.nyxchat.ui.login.PadFingerprintEffect
import com.nyx.nyxchat.ui.login.PhoneUnlockEffect
import com.nyx.nyxchat.ui.login.PinInputSection
import com.nyx.nyxchat.ui.platform.BackHandler
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.utils.elapsedRealtimeMs
import kotlinx.coroutines.delay
import java.util.UUID

private const val ENDED_SHOWN_MS = 2_500L

/** How long the window waits for the group call's to cover it. */
private const val HAND_OVER_MS = 3_000L

/** The screen of the one call: every phase of `docs/protocols/calls.md`, "State machine", generic until the PIN or an unlocked session says otherwise. */
@Composable
fun CallRoot(
    viewModel: CallViewModel,
    onClose: () -> Unit,
    compact: Boolean = false,
    onPinAccepted: () -> Unit = {},
    loginFor: @Composable (pad: String) -> LogInViewModel = { hiltViewModel(key = it) },
) {
    val state by viewModel.state.collectAsState()
    val controls by viewModel.controls.collectAsState()
    val name by viewModel.name.collectAsState()
    val avatar by viewModel.avatar.collectAsState()
    val call = state.shownCall
    LaunchedEffect(call?.presentation, call?.conversationId) {
        viewModel.nameFor(call?.takeIf { it.presentation == CallPresentation.NAMED }?.conversationId)
    }
    // A call that needed a subscription the account lacks: the paywall waits for the main window, which opens it
    LaunchedEffect(state.ended?.failure) {
        if (state.ended?.failure == CallFailure.NEEDS_SUBSCRIPTION) viewModel.askPaywall()
    }
    LaunchedEffect(state.phase, state.handOver) {
        when (state.phase) {
            CallPhase.IDLE -> {
                // Closed first, it would uncover what is behind it before the group call's window is up
                if (state.handOver?.hungUp == false) delay(HAND_OVER_MS)
                onClose()
            }
            CallPhase.ENDED -> {
                delay(ENDED_SHOWN_MS)
                onClose()
            }
            else -> Unit
        }
    }
    // A group call that took the ring opens its own window over this one, which shows the same until it is gone
    var shown by remember { mutableStateOf(state) }
    if (state.phase != CallPhase.IDLE) shown = state
    val second = state.secondCaller.takeUnless { compact }
    val unlocksSecond = !compact && state.asksPinForSecond
    // Back from a pad leaves the ring ringing in its window
    BackHandler(enabled = state.showsPinPad || unlocksSecond) { viewModel.send(CallEvent.AnswerTakenBack) }
    val pinPad: @Composable () -> Unit = {
        PinStep(
            onVerified = {
                onPinAccepted()
                viewModel.send(CallEvent.PinVerified)
            },
            loginFor = loginFor,
        )
    }
    val secondCard: (@Composable () -> Unit)? = second?.let { caller ->
        {
            SecondCaller(
                caller,
                answered = state.waitingIntent == AnswerIntent.ANSWERING,
                onAnswer = { viewModel.send(CallEvent.AnswerWaitingTapped(caller.callId)) },
                onAsked = { viewModel.send(CallEvent.AnswerTakenBack) },
                viewModel,
            )
        }
    }
    val window = LocalCallLook.current.screen
    if (window != null) {
        window(CallScreenUi(shown, controls, name, avatar, viewModel, secondCard, pinPad.takeIf { state.showsPinPad || unlocksSecond }))
    } else {
        Box(modifier = Modifier.callBackdrop()) {
            when {
                state.showsPinPad || unlocksSecond -> Box(modifier = Modifier.navigationBarsPadding()) { pinPad() }
                shown.phase == CallPhase.IDLE -> Unit
                else -> {
                    var cardHeight by remember { mutableIntStateOf(0) }
                    // Here before anyone calls, so that a screen reader says what comes into it
                    Box(
                        modifier = Modifier.zIndex(1f).align(Alignment.TopCenter)
                            .onSizeChanged { cardHeight = it.height }
                            .semantics { liveRegion = LiveRegionMode.Polite },
                    ) { secondCard?.invoke() }
                    CallContent(shown, controls, name, avatar, viewModel, compact, crowded = second != null, cardHeight = with(LocalDensity.current) { cardHeight.toDp() })
                }
            }
        }
    }
    // After the screen, so that its dialog lies over one the window draws the ring in
    if (state.asksAddress) {
        CallIpSheet(
            confirmLabel = stringResource(R.string.call_ip_answer),
            onConfirm = { viewModel.send(CallEvent.AddressConfirmed) },
            onDismiss = { viewModel.send(CallEvent.Decline) },
            // Here it declines, which in a window a stray click or Escape must not
            windowDismissible = false,
        )
    }
}

/** The call itself, under a second caller's card of [cardHeight]: a picture of the peer stays where it is, and everything else moves below the card. */
@Composable
private fun CallContent(
    state: CallState,
    controls: CallControls,
    name: String?,
    avatar: AvatarRef?,
    viewModel: CallViewModel,
    compact: Boolean,
    crowded: Boolean,
    cardHeight: Dp,
) {
    val video = viewModel.video
    val remote by video.remoteVideoLive.collectAsState()
    val local by video.localVideo.collectAsState()
    val named = state.named
    val title = callTitle(state, name)
    val avatarSeed = state.avatarSeed
    val remoteScreen = state.shownCall?.remoteScreenSharing == true
    val inCall = state.phase == CallPhase.ACTIVE || state.phase == CallPhase.RECONNECTING
    val reducedMotion = rememberMotionReduced()
    KeepScreenOn(enabled = named && inCall && (remote || local))
    when {
        compact -> if (inCall) VideoStage(video, named, remote, local, remoteScreen, Modifier.fillMaxSize())
        inCall && remote -> Column(modifier = Modifier.fillMaxSize()) {
            VideoStage(video, named, remote, local, remoteScreen, Modifier.weight(1f).fillMaxWidth(), selfViewTop = cardHeight)
            Column(
                modifier = Modifier.fillMaxWidth().background(NyxTheme.colors.background).navigationBarsPadding().padding(vertical = Dimensions.spacingLarge),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(Dimensions.spacingLarge),
            ) {
                Heading(title, state, controls, name)
                CallActions(state, controls, viewModel, glassHangUp = true, reducedMotion = reducedMotion)
            }
        }
        else -> CallFigure(
            modifier = Modifier.padding(top = cardHeight),
            avatar = { AvatarHalo(title, avatarSeed, avatar, ripples = state.ringsAloud || state.phase == CallPhase.PREPARING || state.phase == CallPhase.OFFERED, reducedMotion) },
            heading = { Heading(title, state, controls, name) },
            between = { if (inCall && local && named) VideoStage(video, named, remote = false, local = true, remoteScreen = false, Modifier.fillMaxSize()) },
            crowded = crowded,
            actions = { CallActions(state, controls, viewModel, glassHangUp = false, reducedMotion = reducedMotion) },
        )
    }
}

@Composable
internal fun PinStep(onVerified: () -> Unit, loginFor: @Composable (pad: String) -> LogInViewModel = { hiltViewModel(key = it) }) {
    // A pad takes only the PIN typed on it, not one that opened this window before
    val pad = rememberSaveable { UUID.randomUUID().toString() }
    val login = loginFor(pad)
    val ui by login.uiState.collectAsState()
    // The login screen's pad can be alive underneath, in a window of its own
    LifecycleResumeEffect(login) {
        login.onPadInFront()
        onPauseOrDispose {}
    }
    // A ring is no time to set the fingerprint up, so the pad never does
    LaunchedEffect(Unit) { login.loadUserData(onCallPad = true) }
    LaunchedEffect(ui.loginSuccess) { if (ui.loginSuccess) onVerified() }
    // The view model lives as long as the window, so what was typed goes with the pad
    DisposableEffect(login) { onDispose { login.forgetTypedPin() } }
    PhoneUnlockEffect(ui.phoneUnlockDue, login)
    PadFingerprintEffect(ui, login)
    PinInputSection(
        isError = ui.showError,
        errorMessage = ui.errorMessage,
        isLockedOut = ui.isLockedOut,
        lockoutMessage = ui.lockoutMessage,
        shouldResetPin = ui.shouldResetPin,
        initialPin = login.typedPin,
        onPinChange = login::onPinChange,
        onPinResetHandled = login::onPinResetHandled,
        subtitle = stringResource(if (ui.pinFirst) R.string.login_pin_first else R.string.login_enter_passcode_instruction),
        onFingerprintClick = if (ui.offersFingerprint) login::requestBiometricAuthentication else null,
        // Blurred behind the system's fingerprint sheet, as the login's pad is
        modifier = if (ui.isBiometricSheetOpen) Modifier.blur(20.dp) else Modifier,
    )
}

@Composable
private fun Heading(title: String, state: CallState, controls: CallControls, name: String?) {
    CallHeading(title, callStatus(state, name)) {
        if (state.phase == CallPhase.ACTIVE && controls.quality != CallQuality.GOOD) {
            Text(
                text = stringResource(R.string.call_poor_connection),
                style = MaterialTheme.typography.bodyMedium,
                color = NyxTheme.colors.content.copy(alpha = 0.7f),
            )
        }
    }
}

/** Whether the screen may say who the call is with. */
internal val CallState.named: Boolean get() = shownCall?.presentation == CallPresentation.NAMED

@Composable
internal fun callTitle(state: CallState, name: String?): String = if (state.named && name != null) name else stringResource(R.string.call_caller_generic)

/** An unnamed call hides who it is, so the colour of its avatar must not give the chat away. */
internal val CallState.avatarSeed: String get() = if (named) shownCall?.conversationId.orEmpty() else ""

/** Minutes and seconds since [connectedAtMs], counting. */
@Composable
internal fun callClock(connectedAtMs: Long?): String {
    val elapsed by produceState(0L, connectedAtMs) {
        if (connectedAtMs == null) return@produceState
        while (true) {
            value = elapsedRealtimeMs() - connectedAtMs
            delay(1_000 - value % 1_000)
        }
    }
    return "%02d:%02d".format(elapsed / 60_000, elapsed / 1_000 % 60)
}

/** How long the call has lasted, or what it waits for. */
@Composable
internal fun callStatus(state: CallState, name: String?): String {
    val clock = callClock(state.call?.connectedAtMs)
    return if (state.phase == CallPhase.ACTIVE) clock else statusText(state, name)
}

@Composable
internal fun CallActions(state: CallState, controls: CallControls, viewModel: CallViewModel, glassHangUp: Boolean, reducedMotion: Boolean) {
    val call = state.call
    when (state.phase) {
        CallPhase.PENDING_UNLOCK -> IncomingActions({ viewModel.send(CallEvent.Decline) }, { viewModel.send(CallEvent.AnswerTapped) }, reducedMotion)
        CallPhase.RINGING -> when {
            state.asksAddress -> HangUp(glass = false) { viewModel.send(CallEvent.HangUp) }
            call?.presentation == CallPresentation.NAMED && call.direction == CallDirection.INCOMING ->
                AcceptActions(call.callId, call.requestedMedia == CallMedia.VIDEO, call.warns, viewModel, reducedMotion)
            else -> IncomingActions({ viewModel.send(CallEvent.Decline) }, { viewModel.send(CallEvent.AnswerTapped) }, reducedMotion)
        }
        CallPhase.FETCHING, CallPhase.PREPARING, CallPhase.OFFERED, CallPhase.ACCEPTING, CallPhase.CONNECTING ->
            HangUp(glass = false) { viewModel.send(CallEvent.HangUp) }
        CallPhase.ACTIVE, CallPhase.RECONNECTING -> InCall(state, controls, viewModel, glassHangUp)
        else -> Unit
    }
}

@Composable
private fun statusText(state: CallState, name: String?): String {
    val call = state.call
    return when (state.phase) {
        CallPhase.PREPARING, CallPhase.OFFERED -> stringResource(if (call?.remoteRinging == true) R.string.call_ringing else R.string.call_calling)
        CallPhase.PENDING_UNLOCK -> stringResource(R.string.call_notification_incoming)
        CallPhase.RINGING -> when {
            state.asksAddress -> stringResource(R.string.call_connecting)
            call?.presentation != CallPresentation.NAMED -> stringResource(R.string.call_notification_incoming)
            call.requestedMedia == CallMedia.VIDEO -> stringResource(R.string.call_incoming_video)
            else -> stringResource(R.string.call_is_calling)
        }
        CallPhase.UNLOCKING, CallPhase.FETCHING, CallPhase.ACCEPTING, CallPhase.CONNECTING -> stringResource(R.string.call_connecting)
        CallPhase.RECONNECTING -> stringResource(R.string.call_reconnecting)
        CallPhase.ENDED -> endedText(state, name)
        CallPhase.ACTIVE, CallPhase.IDLE -> ""
    }
}

@Composable
private fun endedText(state: CallState, name: String?): String {
    val ended = state.ended
    return when {
        ended?.failure == CallFailure.NOT_CALLABLE -> stringResource(R.string.call_error_not_callable, name ?: stringResource(R.string.call_caller_generic))
        ended?.failure == CallFailure.RATE_LIMITED -> stringResource(R.string.call_error_rate_limited)
        ended?.failure == CallFailure.NEEDS_SUBSCRIPTION -> stringResource(R.string.call_error_needs_subscription)
        ended?.failure == CallFailure.UNAVAILABLE || ended?.failure == CallFailure.NO_REPLY -> stringResource(R.string.call_error_unavailable)
        ended?.failure == CallFailure.GROUP_CALL_UNAVAILABLE -> stringResource(R.string.gcall_error_unavailable)
        ended?.outcome == CallOutcome.FAILED -> stringResource(R.string.call_error_media)
        ended?.outcome == CallOutcome.DECLINED -> stringResource(R.string.call_declined)
        ended?.outcome == CallOutcome.BUSY -> stringResource(R.string.call_busy)
        else -> stringResource(R.string.call_ended)
    }
}

package com.nyx.nyxchat.ui.call

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.call.CallEvent
import com.nyx.nyxchat.domain.call.model.CallId
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallView
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.glassFill
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.inapp.LocalInAppNotifier
import com.nyx.nyxchat.ui.platform.AppPermission
import com.nyx.nyxchat.ui.platform.rememberPermissionRequest
import com.nyx.nyxchat.ui.platform.rememberScreenReaderOn
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.utils.rememberPlatformContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

private const val HINT_PERIOD_MS = 1_600
private const val HINT_LIFT_MS = 200
private const val HINT_FADE_MS = 240
private const val HINT_STAGGER_MS = 120
private const val HINT_PEAK_ALPHA = 0.8f
private const val HINT_TEXT_ALPHA = 0.7f
private const val SWIPE_MAX_TRAVEL = 1.25f
private const val SWIPE_TRACK_ALPHA = 0.1f
private const val CHEVRONS = 3
private const val ACCEPT_GLOW_ALPHA = 0.45f
private const val ACCEPT_OUTER_RING_ALPHA = 0.6f

private val ActionColumnWidth = 96.dp
private val ActionOuterRing = 6.dp
private val SwipeThreshold = 96.dp
private val HintLift = 16.dp
private val HintChevron = 20.dp
private val HandleSize = ActionSize + ActionOuterRing * 2
private val HandleBottomGap = 120.dp
private val SmallCircle = 48.dp
private val SmallGlyph = 24.dp
private val CircleGap = 16.dp
private val CardPadding = 12.dp

/** The person's confirmation of the IP warning, good for one answer: taking it clears it, so a later call that rings on the same screen asks again. */
internal class WarningConsent {
    private var given = false

    fun give() {
        given = true
    }

    fun take(): Boolean = given.also { given = false }
}

@Composable
internal fun AcceptActions(callId: CallId, video: Boolean, warns: Boolean, viewModel: CallViewModel, reducedMotion: Boolean) {
    // Keyed by the call, so a sheet or a confirmation of one ring never carries over to the call that takes its place
    key(callId) { AcceptActionsFor(callId, video, warns, viewModel, reducedMotion) }
}

@Composable
private fun AcceptActionsFor(callId: CallId, video: Boolean, warns: Boolean, viewModel: CallViewModel, reducedMotion: Boolean) {
    val ask = rememberAnswer(warns) { media, warned -> viewModel.accept(media, warned, callId) }
    IncomingActions(
        onDecline = { viewModel.send(CallEvent.Decline) },
        onAccept = { ask(if (video) CallMedia.VIDEO else CallMedia.AUDIO) },
        onAcceptAudioOnly = if (video) ({ ask(CallMedia.AUDIO) }) else null,
        reducedMotion = reducedMotion,
    )
}

/** What an answer asks before it goes to [onAnswer]: the IP warning where the call [warns], then the permissions. */
@Composable
private fun rememberAnswer(warns: Boolean, onAnswer: (media: CallMedia, warned: Boolean) -> Unit): (CallMedia) -> Unit {
    var wanted by remember { mutableStateOf(CallMedia.AUDIO) }
    var confirming by remember { mutableStateOf<CallMedia?>(null) }
    val consent = remember { WarningConsent() }
    val context = rememberPlatformContext()
    val notifier = LocalInAppNotifier.current
    // Microphone first; a refused camera answers with audio only (`docs/protocols/calls.md`, "On the device")
    val askPermissions = rememberPermissionRequest { outcome ->
        // Taken first, so a refusal below does not leave a confirmation for the next call that rings here
        val warned = consent.take()
        // An interrupted question names no permission at all, and is no grant
        if (outcome.granted[AppPermission.Microphone] != true) {
            notifier.show(callPermissionNotice(R.string.call_permission_microphone, outcome.canAskAgain, context))
            return@rememberPermissionRequest
        }
        onAnswer(if (wanted == CallMedia.VIDEO && outcome.granted[AppPermission.Camera] != false) CallMedia.VIDEO else CallMedia.AUDIO, warned)
    }
    confirming?.let { media ->
        CallIpSheet(
            confirmLabel = stringResource(R.string.call_ip_answer),
            onConfirm = {
                confirming = null
                consent.give()
                wanted = media
                askPermissions(callPermissions(media))
            },
            onDismiss = { confirming = null },
        )
    }
    return { media ->
        if (warns) {
            confirming = media
        } else {
            wanted = media
            askPermissions(callPermissions(media))
        }
    }
}

/**
 * The card of a second caller at the top of the call screen, which names nobody. The person's Answer comes back as [answered] once the phone is
 * unlocked for it, and is asked through then; [onAsked] takes it back, so that a refusal leaves the card to be tapped again.
 */
@Composable
internal fun SecondCaller(call: CallView, answered: Boolean, onAnswer: () -> Unit, onAsked: () -> Unit, viewModel: CallViewModel) {
    key(call.callId) {
        val ask = rememberAnswer(call.warns) { _, warned -> viewModel.send(CallEvent.EndAndAnswerWaiting(call.callId, warned)) }
        LaunchedEffect(answered) {
            if (answered) {
                onAsked()
                ask(CallMedia.AUDIO)
            }
        }
        // The circles stand beside the text while its longest word leaves them room, and under it otherwise
        FlowRow(
            modifier = Modifier
                .padding(horizontal = Dimensions.contentPaddingHorizontal, vertical = Dimensions.spacingSmall)
                .widthIn(max = Dimensions.contentMaxWidth)
                .fillMaxWidth()
                .glassFill(RoundedCornerShape(Dimensions.modalCornerRadius))
                .padding(horizontal = Dimensions.spacingMedium, vertical = CardPadding),
            horizontalArrangement = Arrangement.spacedBy(CircleGap, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.call_notification_incoming),
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyLarge,
                color = NyxTheme.colors.content,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(CircleGap)) {
                AnswerCircle(onAnswer, SmallCircle, SmallGlyph)
                DeclineCircle({ viewModel.send(CallEvent.DeclineWaiting) }, SmallCircle, SmallGlyph)
            }
        }
    }
}

@Composable
internal fun IncomingActions(onDecline: () -> Unit, onAccept: () -> Unit, reducedMotion: Boolean, onAcceptAudioOnly: (() -> Unit)? = null) {
    LocalCallLook.current.incoming?.let { window ->
        window(onDecline, onAccept, onAcceptAudioOnly)
        return
    }
    if (rememberScreenReaderOn()) AnswerButtons(onDecline, onAccept, onAcceptAudioOnly) else SwipeToAnswer(onDecline, onAccept, onAcceptAudioOnly, reducedMotion)
}

private fun Modifier.acceptGlow(color: Color): Modifier = this
    .drawBehind { drawCircle(Brush.radialGradient(listOf(color.copy(alpha = ACCEPT_GLOW_ALPHA), Color.Transparent), radius = size.minDimension * 0.9f)) }
    .border(1.dp, color.copy(alpha = ACCEPT_OUTER_RING_ALPHA), CircleShape)

/**
 * The Google Phone and WhatsApp handle: swipe up past [SwipeThreshold] to answer, down to decline,
 * and let go to commit; a shorter drag springs back. Until the first touch it lifts and settles with
 * chevrons above it. A screen reader gets [AnswerButtons] instead, and this handle's two custom actions.
 */
@Composable
private fun SwipeToAnswer(onDecline: () -> Unit, onAccept: () -> Unit, onAcceptAudioOnly: (() -> Unit)?, reducedMotion: Boolean) {
    val density = LocalDensity.current
    val threshold = with(density) { SwipeThreshold.toPx() }
    val lifted = with(density) { HintLift.toPx() }
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val drag = remember { Animatable(0f) }
    val lift = remember { Animatable(0f) }
    var touched by remember { mutableStateOf(false) }
    LaunchedEffect(touched, reducedMotion) {
        if (touched || reducedMotion) return@LaunchedEffect
        while (true) {
            launch {
                lift.animateTo(-lifted, tween(HINT_LIFT_MS))
                lift.animateTo(0f, spring(Spring.DampingRatioMediumBouncy))
            }
            delay(HINT_PERIOD_MS.toLong())
        }
    }
    val pastThreshold = abs(drag.value) >= threshold
    LaunchedEffect(pastThreshold) { if (pastThreshold) haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate) }
    val down = (drag.value / threshold).coerceIn(0f, 1f)
    val up = (-drag.value / threshold).coerceIn(0f, 1f)
    val color = lerp(NyxTheme.colors.onlineGreen, NyxTheme.colors.danger, down)
    val answer = stringResource(R.string.call_answer)
    val decline = stringResource(R.string.call_decline)
    val release = { commit: Boolean ->
        scope.launch {
            val end = drag.value
            if (commit && end <= -threshold) {
                onAccept()
            } else if (commit && end >= threshold) {
                onDecline()
            }
            drag.animateTo(0f, spring())
        }
    }
    BoxWithConstraints(modifier = Modifier.fillMaxWidth().height(HandleSize + HandleBottomGap - Dimensions.spacingXLarge)) {
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .offset(y = -SwipeThreshold)
                .size(width = HandleSize, height = HandleSize + SwipeThreshold)
                .graphicsLayer { alpha = up }
                .background(NyxTheme.colors.content.copy(alpha = SWIPE_TRACK_ALPHA), CircleShape),
        )
        if (!touched) {
            Column(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .offset(y = -HintChevron * CHEVRONS)
                    .graphicsLayer { translationY = lift.value },
            ) {
                HintChevrons(reducedMotion)
            }
        }
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .size(HandleSize)
                .semantics {
                    contentDescription = answer
                    customActions = listOf(
                        CustomAccessibilityAction(answer) {
                            onAccept()
                            true
                        },
                        CustomAccessibilityAction(decline) {
                            onDecline()
                            true
                        },
                    )
                }
                .pointerInput(threshold) {
                    detectVerticalDragGestures(
                        onDragStart = { touched = true },
                        onDragEnd = { release(true) },
                        onDragCancel = { release(false) },
                        onVerticalDrag = { change, delta ->
                            change.consume()
                            scope.launch { drag.snapTo((drag.value + delta).coerceIn(-threshold * SWIPE_MAX_TRAVEL, threshold * SWIPE_MAX_TRAVEL)) }
                        },
                    )
                },
        ) {
            Box(
                modifier = Modifier
                    .offset { IntOffset(0, (drag.value + lift.value).roundToInt()) }
                    .size(HandleSize)
                    .acceptGlow(color),
                contentAlignment = Alignment.Center,
            ) {
                Box(modifier = Modifier.size(ActionSize).background(color, CircleShape), contentAlignment = Alignment.Center) {
                    NyxIcon(NyxIcons.PhoneFilled, null, Modifier.size(ControlGlyph), NyxTheme.colors.onContent.copy(alpha = 1f - down))
                    NyxIcon(NyxIcons.PhoneOff, null, Modifier.size(ControlGlyph), NyxTheme.colors.content.copy(alpha = down))
                }
            }
        }
        Text(
            text = stringResource(if (drag.value > 0f) R.string.call_release_to_decline else R.string.call_swipe_to_answer),
            style = MaterialTheme.typography.bodyMedium,
            color = NyxTheme.colors.content.copy(alpha = HINT_TEXT_ALPHA),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .offset(y = HandleSize + Dimensions.textGap)
                .offset { IntOffset(0, (drag.value + lift.value).roundToInt()) },
        )
        if (onAcceptAudioOnly != null) {
            Box(modifier = Modifier.offset(x = maxWidth / 4 - ControlTarget / 2, y = (HandleSize - ControlTarget) / 2).size(ControlTarget)) {
                GlassButton(
                    text = "",
                    onClick = onAcceptAudioOnly,
                    size = ButtonSize.Medium,
                    icon = NyxIcons.VideoOff,
                    isRound = true,
                    contentDescription = stringResource(R.string.call_answer_without_video),
                )
            }
        }
    }
}

@Composable
private fun HintChevrons(reducedMotion: Boolean) {
    val transition = rememberInfiniteTransition(label = "chevrons")
    repeat(CHEVRONS) { row ->
        val order = CHEVRONS - 1 - row
        val alpha = if (reducedMotion) {
            HINT_PEAK_ALPHA
        } else {
            val start = order * HINT_STAGGER_MS
            transition.animateFloat(
                initialValue = 0f,
                targetValue = 0f,
                animationSpec = infiniteRepeatable(
                    keyframes {
                        durationMillis = HINT_PERIOD_MS
                        0f at 0
                        0f at start
                        HINT_PEAK_ALPHA at start + HINT_FADE_MS
                        0f at start + 2 * HINT_FADE_MS
                    },
                ),
                label = "chevron$order",
            ).value
        }
        NyxIcon(NyxIcons.ChevronUp, null, Modifier.size(HintChevron), NyxTheme.colors.content.copy(alpha = alpha))
    }
}

@Composable
private fun AnswerButtons(onDecline: () -> Unit, onAccept: () -> Unit, onAcceptAudioOnly: (() -> Unit)?) {
    val acceptAt = if (onAcceptAudioOnly == null) 1f / 3 else 1f / 4
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        ActionSlot(
            label = stringResource(R.string.call_answer),
            ring = Modifier.acceptGlow(NyxTheme.colors.onlineGreen),
            modifier = Modifier.offset(x = maxWidth * acceptAt - ActionColumnWidth / 2),
        ) {
            AnswerCircle(onAccept)
        }
        if (onAcceptAudioOnly != null) {
            ActionSlot(label = null, ring = Modifier, modifier = Modifier.offset(x = maxWidth / 2 - ActionColumnWidth / 2)) {
                GlassButton(
                    text = "",
                    onClick = onAcceptAudioOnly,
                    size = ButtonSize.Medium,
                    icon = NyxIcons.VideoOff,
                    isRound = true,
                    contentDescription = stringResource(R.string.call_answer_without_video),
                )
            }
        }
        ActionSlot(
            label = stringResource(R.string.call_decline),
            ring = Modifier,
            modifier = Modifier.offset(x = maxWidth * (1f - acceptAt) - ActionColumnWidth / 2),
        ) {
            DeclineCircle(onDecline)
        }
    }
}

@Composable
private fun ActionSlot(label: String?, ring: Modifier, modifier: Modifier, content: @Composable () -> Unit) {
    Column(
        modifier = modifier.width(ActionColumnWidth),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Dimensions.paragraphGap),
    ) {
        Box(modifier = Modifier.size(ActionSize + ActionOuterRing * 2).then(ring), contentAlignment = Alignment.Center) { content() }
        if (label != null) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = NyxTheme.colors.content,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun AnswerCircle(onClick: () -> Unit, size: Dp = ActionSize, glyphSize: Dp = ControlGlyph) {
    CircleButton(Modifier.background(NyxTheme.colors.onlineGreen, CircleShape), stringResource(R.string.call_answer), onClick, size) {
        NyxIcon(NyxIcons.PhoneFilled, contentDescription = null, modifier = Modifier.size(glyphSize), tint = NyxTheme.colors.onContent)
    }
}

@Composable
private fun DeclineCircle(onClick: () -> Unit, size: Dp = ActionSize, glyphSize: Dp = ControlGlyph) {
    CircleButton(Modifier.background(NyxTheme.colors.danger, CircleShape), stringResource(R.string.call_decline), onClick, size) {
        NyxIcon(NyxIcons.PhoneOff, contentDescription = null, modifier = Modifier.size(glyphSize), tint = NyxTheme.colors.content)
    }
}

private fun callPermissions(media: CallMedia): List<AppPermission> = if (media == CallMedia.VIDEO) listOf(AppPermission.Microphone, AppPermission.Camera) else listOf(AppPermission.Microphone)

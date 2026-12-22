package com.nyx.nyxchat.ui.chat.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.LayoutDirection
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.platform.excludeSystemGestures
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import kotlinx.coroutines.delay

/**
 * The composer's hold-to-record mic (`docs/protocols/attachments.md`, "On the device"), where the Send button
 * stands while the draft is empty, and drawn as it is: the same round glass button and glyph inset.
 *
 * - **Touch.** Pressing calls [onPress], which starts the recording; letting go calls [onRelease],
 *   which keeps the note. Sliding the finger towards the start edge (left, or right in a
 *   right-to-left layout) reports how far it went through [onSlide], from 0 to 1, and at
 *   [Dimensions.composerVoiceCancelDistance] calls [onCancel] instead; lifting the finger after
 *   that does nothing more. Sliding up by [Dimensions.composerVoiceLockDistance] calls [onLock]
 *   instead, to the same end: the recording goes on and the caller shows its own controls. Of a
 *   diagonal slide the larger axis, as a share of its distance, counts; a lock pill above the
 *   mic closes its shackle as the finger comes up to it. A gesture the platform takes away (a dialog, the app leaving the
 *   foreground, the control leaving the screen) counts as letting go. A short tap is a press and a
 *   release like any other; the caller decides it was too short. A second finger is ignored. The
 *   control is excluded from the system's edge gestures, so a slide that starts near the end edge
 *   cancels the recording rather than going back.
 * - **Screen readers** cannot hold, so the control is a toggle for them: its click starts a locked
 *   recording, and while [recording] it stops and keeps it, with "Cancel recording" as a custom
 *   action and "Recording" as its state.
 *
 * While [recording] the button grows by [AttachmentDefaults.VOICE_RECORDING_SCALE], so the
 * finger's surroundings show it is held.
 */
@Composable
fun VoiceRecordButton(
    recording: Boolean,
    onPress: () -> Unit,
    onRelease: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    onSlide: (Float) -> Unit = {},
    onLock: () -> Unit = {},
) {
    val label = stringResource(R.string.content_desc_voice_record)
    val stopLabel = stringResource(R.string.attachment_voice_record_stop)
    val cancelLabel = stringResource(R.string.attachment_voice_record_cancel)
    val recordingState = stringResource(R.string.attachment_voice_recording)

    val currentOnPress by rememberUpdatedState(onPress)
    val currentOnRelease by rememberUpdatedState(onRelease)
    val currentOnCancel by rememberUpdatedState(onCancel)
    val currentOnSlide by rememberUpdatedState(onSlide)
    val currentOnLock by rememberUpdatedState(onLock)
    val layoutDirection = LocalLayoutDirection.current
    val cancelDistancePx = with(LocalDensity.current) { Dimensions.composerVoiceCancelDistance.toPx() }
    val lockDistancePx = with(LocalDensity.current) { Dimensions.composerVoiceLockDistance.toPx() }
    val lockPillPx = with(LocalDensity.current) { Dimensions.composerVoiceLockPillHeight.toPx() }
    val haptics by rememberUpdatedState(LocalHapticFeedback.current)
    var lockProgress by remember { mutableFloatStateOf(0f) }
    var lockedByDrag by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(targetValue = if (recording) AttachmentDefaults.VOICE_RECORDING_SCALE else 1f, label = "voiceRecordScale")

    Box(
        modifier = modifier
            .size(Dimensions.minTouchTarget)
            // The mic sits by the end edge, partly inside the system's back gesture: a slide to
            // cancel that starts there would leave the chat instead
            .excludeSystemGestures()
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .pointerInput(layoutDirection, cancelDistancePx, lockDistancePx) {
                awaitEachGesture {
                    // The Initial pass, so the glass button underneath never sees the hold as a click
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    down.consume()
                    lockProgress = 0f
                    lockedByDrag = false
                    currentOnPress()
                    haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                    var ended = false
                    try {
                        while (true) {
                            val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
                            change.consume()
                            if (!change.pressed) break
                            val slide = voiceSlideOf(
                                change.position.x - down.position.x,
                                change.position.y - down.position.y,
                                cancelDistancePx,
                                lockDistancePx,
                                layoutDirection,
                            )
                            currentOnSlide(slide.cancel)
                            lockProgress = slide.lock
                            if (slide.cancel >= 1f) {
                                ended = true
                                haptics.performHapticFeedback(HapticFeedbackType.Reject)
                                currentOnCancel()
                                break
                            }
                            if (slide.lock >= 1f) {
                                // The lock itself is called once the pill has shown its closed padlock and faded
                                ended = true
                                haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                                lockedByDrag = true
                                break
                            }
                        }
                    } finally {
                        currentOnSlide(0f)
                        if (!lockedByDrag) lockProgress = 0f
                        if (!ended) currentOnRelease()
                    }
                }
            }
            .clearAndSetSemantics {
                contentDescription = label
                role = Role.Button
                if (recording) {
                    stateDescription = recordingState
                    customActions = listOf(
                        CustomAccessibilityAction(cancelLabel) {
                            currentOnCancel()
                            true
                        },
                    )
                }
                onClick(label = if (recording) stopLabel else label) {
                    if (recording) {
                        currentOnRelease()
                    } else {
                        // A screen reader cannot hold or slide, so its click starts a recording that is already locked
                        currentOnPress()
                        currentOnLock()
                    }
                    true
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (recording) {
            val enter = remember { Animatable(0f) }
            LaunchedEffect(Unit) {
                enter.animateTo(1f, tween(LOCK_PILL_ENTER_MS, delayMillis = LOCK_PILL_ENTER_DELAY_MS, easing = DecelerateEasing))
            }
            val fade by animateFloatAsState(
                targetValue = if (lockedByDrag) 0f else 1f,
                animationSpec = tween(LOCK_PILL_FADE_MS, delayMillis = if (lockedByDrag) LOCK_PILL_FADE_DELAY_MS else 0),
                label = "voiceLockPillFade",
            )
            if (lockedByDrag) {
                LaunchedEffect(Unit) {
                    delay((LOCK_PILL_FADE_DELAY_MS + LOCK_PILL_FADE_MS).toLong())
                    currentOnLock()
                }
            }
            val motion = lockPillMotion(lockProgress, lockedByDrag, Dimensions.composerVoiceLockPillHeight, Dimensions.composerVoiceLockPillWidth)
            VoiceLockPill(
                motion = motion,
                modifier = Modifier
                    .clearAndSetSemantics {}
                    .graphicsLayer {
                        // It fades in where it stands; only its bottom end moves, up from the button's centre
                        alpha = enter.value * fade
                        translationY = -lockPillPx + motion.height.toPx() / 2
                    },
            )
        }
        GlassButton(
            text = "",
            onClick = {},
            isRound = true,
            icon = NyxIcons.Microphone,
            size = ButtonSize.Small,
        )
    }
}

private const val LOCK_PILL_ENTER_MS = 200
private const val LOCK_PILL_ENTER_DELAY_MS = 400
private const val LOCK_PILL_FADE_MS = 200

// The closed padlock crossfades in and stays a moment before the pill fades
private const val LOCK_PILL_FADE_DELAY_MS = LOCK_ICON_CROSSFADE_MS + 200

/** How far a slide has gone towards cancelling, [cancel], or towards locking, [lock], each from 0 to 1; one of them is always 0. */
internal data class VoiceSlide(val cancel: Float, val lock: Float)

/** The slide of a finger that moved [dx] and [dy] pixels, where the axis that has gone further as a share of its distance counts alone. */
internal fun voiceSlideOf(dx: Float, dy: Float, cancelDistancePx: Float, lockDistancePx: Float, layoutDirection: LayoutDirection): VoiceSlide {
    val cancel = slideToCancelProgress(dx, cancelDistancePx, layoutDirection)
    val lock = if (lockDistancePx <= 0f) 0f else (-dy / lockDistancePx).coerceIn(0f, 1f)
    return if (lock > cancel) VoiceSlide(0f, lock) else VoiceSlide(cancel, 0f)
}

/**
 * How far a finger that moved [dx] pixels from where it pressed has slid towards the start edge,
 * from 0 to 1, where 1 is [distancePx]: leftwards in a left-to-right layout, rightwards in a
 * right-to-left one. A move towards the end edge counts as none.
 */
internal fun slideToCancelProgress(dx: Float, distancePx: Float, layoutDirection: LayoutDirection): Float {
    if (distancePx <= 0f) return 0f
    val towardsStart = if (layoutDirection == LayoutDirection.Ltr) -dx else dx
    return (towardsStart / distancePx).coerceIn(0f, 1f)
}

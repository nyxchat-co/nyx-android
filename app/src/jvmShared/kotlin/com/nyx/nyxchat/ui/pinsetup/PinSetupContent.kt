package com.nyx.nyxchat.ui.pinsetup

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.keyframes
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.IntOffset
import com.nyx.nyxchat.ui.components.PinEntryBody
import kotlinx.coroutines.delay

/** Pause between the two buzzes of the "no-no" haptic pattern. */
private const val HAPTIC_GAP_MS = 150L

/** Shake keyframe timings, in milliseconds from the start of the animation. */
private const val SHAKE_DURATION_MS = 400

/**
 * A [PinEntryBody] with the shake and the buzz of a rejected PIN.
 *
 * Stateless and screen-agnostic — every string, the digits, and the error flag arrive as
 * inputs. [PinSetupScreen] (onboarding), [com.nyx.nyxchat.ui.pinsetup.ChangePinScreen] and
 * [com.nyx.nyxchat.ui.duress.DuressPinScreen] (Settings) render this, so the flows cannot
 * drift apart visually while owning completely different business rules.
 *
 * The shake and haptic are driven by *trigger* inputs plus a "handled" callback rather than by
 * an animation the caller owns: the animation has to restart on every failed attempt, including
 * two identical failures in a row, which a plain boolean state read cannot express.
 */
@Composable
fun PinSetupContent(
    title: String,
    subtitle: String,
    enteredPin: String,
    isError: Boolean,
    onDigitPressed: (String) -> Unit,
    onBackspacePressed: () -> Unit,
    modifier: Modifier = Modifier,
    statusMessage: String? = null,
    errorMessage: String? = null,
    shouldShake: Boolean = false,
    onShakeHandled: () -> Unit = {},
    shouldVibrate: Boolean = false,
    onVibrateHandled: () -> Unit = {},
    topBar: (@Composable () -> Unit)? = null,
) {
    val hapticFeedback = LocalHapticFeedback.current
    val shakeOffset = remember { Animatable(0f) }

    LaunchedEffect(shouldVibrate) {
        if (!shouldVibrate) return@LaunchedEffect
        // Two short buzzes read as "no", where one reads as "accepted".
        hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
        delay(HAPTIC_GAP_MS)
        hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
        onVibrateHandled()
    }

    LaunchedEffect(shouldShake) {
        if (!shouldShake) return@LaunchedEffect
        shakeOffset.animateTo(
            targetValue = 0f,
            animationSpec = keyframes {
                durationMillis = SHAKE_DURATION_MS
                -10f at 50
                10f at 100
                -10f at 150
                10f at 200
                -10f at 250
                0f at SHAKE_DURATION_MS
            },
        )
        onShakeHandled()
    }

    // No Scaffold: the app Scaffold around this screen already pads for every system bar, and
    // a second set of insets here would lift the keys by a navigation bar.
    Surface(
        modifier = modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        PinEntryBody(
            title = title,
            subtitle = subtitle,
            enteredPin = enteredPin,
            isError = isError,
            onDigitPressed = onDigitPressed,
            onBackspacePressed = onBackspacePressed,
            modifier = Modifier.fillMaxSize(),
            inputModifier = Modifier.offset { IntOffset(shakeOffset.value.toInt(), 0) },
            topBar = topBar,
            statusMessage = statusMessage,
            errorMessage = errorMessage,
        )
    }
}

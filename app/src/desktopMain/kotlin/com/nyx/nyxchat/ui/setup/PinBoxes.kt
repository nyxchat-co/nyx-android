package com.nyx.nyxchat.ui.setup

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.components.CLEAR_STAGGER_MILLIS
import com.nyx.nyxchat.ui.components.PIN_INDICATOR_COUNT
import com.nyx.nyxchat.ui.components.PinSlot
import com.nyx.nyxchat.ui.components.PinStar
import com.nyx.nyxchat.ui.components.assignPinStars
import com.nyx.nyxchat.ui.components.enteredPinDigitCount
import com.nyx.nyxchat.ui.components.rememberMotionReduced
import com.nyx.nyxchat.ui.theme.NyxTheme

private val BoxShape = RoundedCornerShape(12.dp)
private const val EDGE_ALPHA_DARK = 0.3f
private const val EDGE_ALPHA_LIGHT = 0.18f
private const val FILL_ALPHA = 0.05f
private const val CARET_PERIOD_MILLIS = 1100
private const val SHAKE_MILLIS = 400

/** The PIN typed on a keyboard: a box for each digit, the phone's asterisks in the filled ones and a caret in the next. */
@Composable
internal fun PinBoxes(enteredPin: String, isError: Boolean, focused: Boolean, modifier: Modifier = Modifier, caretInError: Boolean = false) {
    val count = enteredPinDigitCount(enteredPin)
    val spoken = stringResource(R.string.content_desc_pin_progress, count, PIN_INDICATOR_COUNT)
    val still = rememberMotionReduced()
    val stars = remember { arrayOfNulls<PinStar>(PIN_INDICATOR_COUNT) }
    assignPinStars(stars, count)
    val previous = remember { intArrayOf(0) }
    val clearedTogether = previous[0] - count > 1
    SideEffect { previous[0] = count }
    SecureTyping(focused)

    // Digits run left to right in every language
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(
            modifier = modifier.clearAndSetSemantics { contentDescription = spoken },
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            repeat(PIN_INDICATOR_COUNT) { index ->
                val active = focused && index == count && (!isError || caretInError)
                PinBox(active = active, isError = isError) {
                    PinSlot(
                        star = stars[index],
                        filled = index < count,
                        clearDelayMillis = if (clearedTogether) (index - count) * CLEAR_STAGGER_MILLIS else 0L,
                        ringColor = Color.Transparent,
                        dotColor = if (isError) NyxTheme.colors.errorTextSoft else NyxTheme.colors.content,
                        reducedMotion = still,
                        cell = 32.dp,
                    )
                    if (active) Caret(still)
                }
            }
        }
    }
}

@Composable
private fun PinBox(active: Boolean, isError: Boolean, content: @Composable () -> Unit) {
    val colors = NyxTheme.colors
    val edge = when {
        isError -> colors.errorTextSoft
        active -> colors.content
        else -> colors.content.copy(alpha = if (colors.isDark) EDGE_ALPHA_DARK else EDGE_ALPHA_LIGHT)
    }
    Box(
        modifier = Modifier
            .size(width = 46.dp, height = 54.dp)
            .background(colors.content.copy(alpha = FILL_ALPHA), BoxShape)
            .border(if (active) 2.dp else 1.dp, edge, BoxShape),
        contentAlignment = Alignment.Center,
    ) { content() }
}

@Composable
private fun Caret(still: Boolean) {
    val shown = if (still) {
        1f
    } else {
        val blink by rememberInfiniteTransition().animateFloat(
            initialValue = 1f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                keyframes {
                    durationMillis = CARET_PERIOD_MILLIS
                    1f at CARET_PERIOD_MILLIS / 2 - 1
                    0f at CARET_PERIOD_MILLIS / 2
                    0f at CARET_PERIOD_MILLIS - 1
                },
            ),
        )
        blink
    }
    Box(Modifier.alpha(shown).width(1.5.dp).height(22.dp).background(NyxTheme.colors.content))
}

/**
 * The keys of a PIN typed on a keyboard: digits and Backspace, and [onOther] for the rest. A key held down repeats: it types one
 * digit, or it would fill the PIN and confirm it too.
 */
@Composable
internal fun rememberPinKeys(onDigit: (String) -> Unit, onBackspace: () -> Unit, onOther: (Key) -> Boolean = { false }): (KeyEvent) -> Boolean {
    var held by remember { mutableStateOf<Key?>(null) }
    return keys@{ event ->
        if (event.type == KeyEventType.KeyUp && event.key == held) held = null
        if (event.type != KeyEventType.KeyDown) return@keys false
        val repeated = event.key == held
        held = event.key
        if (repeated && event.key != Key.Backspace) return@keys true
        val digit = event.pinDigit()
        when {
            digit != null -> onDigit(digit)
            event.key == Key.Backspace -> onBackspace()
            else -> return@keys onOther(event.key)
        }
        true
    }
}

/** The shake of boxes whose PIN was refused, run once each time [trigger] turns on; [onHandled] ends it. */
@Composable
internal fun rememberShake(trigger: Boolean, onHandled: () -> Unit): Modifier {
    val shake = remember { Animatable(0f) }
    val still = rememberMotionReduced()
    LaunchedEffect(trigger) {
        if (!trigger) return@LaunchedEffect
        if (!still) {
            shake.animateTo(
                0f,
                keyframes {
                    durationMillis = SHAKE_MILLIS
                    -10f at 50
                    10f at 100
                    -10f at 150
                    10f at 200
                    -10f at 250
                },
            )
        }
        onHandled()
    }
    return Modifier.offset { IntOffset(shake.value.dp.roundToPx(), 0) }
}

/**
 * The digit a key press types, or null. The digit keys count without Shift too, for the layouts that need it (AZERTY), and the
 * digits of other scripts type the digit they stand for.
 */
internal fun KeyEvent.pinDigit(): String? {
    if (isCtrlPressed || isMetaPressed || isAltPressed) return null
    val typed = Character.digit(utf16CodePoint, 10)
    return (if (typed >= 0) typed else DigitKeys[key])?.toString()
}

private val DigitKeys = mapOf(
    Key.Zero to 0,
    Key.One to 1,
    Key.Two to 2,
    Key.Three to 3,
    Key.Four to 4,
    Key.Five to 5,
    Key.Six to 6,
    Key.Seven to 7,
    Key.Eight to 8,
    Key.Nine to 9,
    Key.NumPad0 to 0,
    Key.NumPad1 to 1,
    Key.NumPad2 to 2,
    Key.NumPad3 to 3,
    Key.NumPad4 to 4,
    Key.NumPad5 to 5,
    Key.NumPad6 to 6,
    Key.NumPad7 to 7,
    Key.NumPad8 to 8,
    Key.NumPad9 to 9,
)

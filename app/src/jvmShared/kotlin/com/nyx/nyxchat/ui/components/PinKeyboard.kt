package com.nyx.nyxchat.ui.components

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.NyxTestTags
import com.nyx.nyxchat.ui.icons.NyxGlyph
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.NyxTheme

/**
 * The keypad's measured sizes: one [keySize] for every key and one [gap] between keys, both
 * the same in every row.
 */
internal data class PinKeypadMetrics(val keySize: Dp, val gap: Dp)

/**
 * Derives the keypad's key size and gap from the room it has.
 *
 * Keys are [Dimensions.pinKeyMaxSize] with [Dimensions.pinKeyGap] between them whenever the
 * four rows and three columns fit. On a shorter or narrower area the gaps close first, down to
 * [PIN_KEY_MIN_GAP], so the keys keep their full size as long as they can; past that the keys
 * shrink, never below [Dimensions.minTouchTarget], and stay circles of one size.
 * An unbounded dimension is passed as [Dp.Infinity] and does not limit the result.
 */
internal fun pinKeypadMetrics(
    maxWidth: Dp,
    maxHeight: Dp,
): PinKeypadMetrics {
    val across = fit(maxWidth, PIN_KEYPAD_COLUMNS)
    val down = fit(maxHeight, PIN_KEYPAD_ROWS)
    return PinKeypadMetrics(keySize = minOf(across.keySize, down.keySize), gap = minOf(across.gap, down.gap))
}

/** The key size and the gap that fit [count] keys in a row or a column [extent] long. */
private fun fit(extent: Dp, count: Int): PinKeypadMetrics {
    val key = Dimensions.pinKeyMaxSize
    val gaps = count - 1
    return when {
        extent >= key * count + Dimensions.pinKeyGap * gaps -> PinKeypadMetrics(key, Dimensions.pinKeyGap)
        extent >= key * count + PIN_KEY_MIN_GAP * gaps -> PinKeypadMetrics(key, (extent - key * count) / gaps)
        else -> PinKeypadMetrics(maxOf((extent - PIN_KEY_MIN_GAP * gaps) / count, Dimensions.minTouchTarget), PIN_KEY_MIN_GAP)
    }
}

/** The narrowest the gap between keys gets before the keys themselves shrink. */
internal val PIN_KEY_MIN_GAP = 12.dp

/** The height of the keypad at its smallest, with every key at the touch-target floor. */
internal fun pinKeypadMinHeight(): Dp {
    val smallest = pinKeypadMetrics(maxWidth = 0.dp, maxHeight = 0.dp)
    return smallest.keySize * PIN_KEYPAD_ROWS + smallest.gap * (PIN_KEYPAD_ROWS - 1)
}

private const val PIN_KEYPAD_COLUMNS = 3
private const val PIN_KEYPAD_ROWS = 4

private val PIN_KEYPAD_DIGIT_ROWS = listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"))

/**
 * The PIN keypad. It sizes itself from the space it is given (see [pinKeypadMetrics]), so the
 * parent may be short and the status line above it may come and go without a key losing its
 * shape.
 */
@Composable
fun PinKeyboard(
    onKeyPress: (String) -> Unit,
    onBackspace: () -> Unit,
    modifier: Modifier = Modifier,
    onFingerprintClick: (() -> Unit)? = null,
) {
    BoxWithConstraints(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center,
    ) {
        val metrics = pinKeypadMetrics(maxWidth = maxWidth, maxHeight = maxHeight)
        // The dial pad reads 1-2-3 left to right in every language, like a phone's.
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Column(
                verticalArrangement = Arrangement.spacedBy(metrics.gap),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                PIN_KEYPAD_DIGIT_ROWS.forEach { digits ->
                    Row(horizontalArrangement = Arrangement.spacedBy(metrics.gap)) {
                        digits.forEach { digit ->
                            KeyboardButton(text = digit, keySize = metrics.keySize, onClick = { onKeyPress(digit) })
                        }
                    }
                }

                // Last row: the fingerprint or an empty cell, 0, backspace.
                Row(horizontalArrangement = Arrangement.spacedBy(metrics.gap)) {
                    if (onFingerprintClick != null) {
                        IconKey(NyxIcons.Fingerprint, R.string.content_desc_fingerprint_button, metrics.keySize, NyxTestTags.PIN_KEY_FINGERPRINT, onFingerprintClick)
                    } else {
                        Spacer(modifier = Modifier.requiredSize(metrics.keySize))
                    }
                    KeyboardButton(text = "0", keySize = metrics.keySize, onClick = { onKeyPress("0") })
                    IconKey(NyxIcons.Backspace, R.string.content_desc_pin_backspace, metrics.keySize, NyxTestTags.PIN_KEY_BACKSPACE, onBackspace)
                }
            }
        }
    }
}

@Composable
private fun KeyboardButton(
    text: String,
    keySize: Dp,
    onClick: () -> Unit,
) {
    // The digit is drawn in proportion to its key (28sp on a 72dp key), not scaled again by
    // the system font size: a key can shrink to the touch-target floor, and a 200% digit would be
    // clipped by the round shape. The keypad's digits are the one place that is fixed-size.
    val digitSize = with(LocalDensity.current) { (keySize * DIGIT_TO_KEY).toSp() }
    KeyShell(keySize = keySize, tag = NyxTestTags.pinKey(text), onClick = onClick) {
        Text(
            text = text,
            color = NyxTheme.colors.content,
            fontSize = digitSize,
            fontWeight = FontWeight.Light,
            fontFamily = BricolageGrotesque,
            letterSpacing = digitSize * LETTER_SPACING_TO_DIGIT,
        )
    }
}

@Composable
private fun IconKey(
    glyph: NyxGlyph,
    @StringRes description: Int,
    keySize: Dp,
    tag: String,
    onClick: () -> Unit,
) {
    KeyShell(keySize = keySize, tag = tag, onClick = onClick) {
        NyxIcon(
            glyph = glyph,
            contentDescription = stringResource(description),
            tint = NyxTheme.colors.content,
            modifier = Modifier.size(24.dp),
        )
    }
}

/** The round key: glass fill and rim around [content]. A fixed square, so always a circle. */
@Composable
private fun KeyShell(
    keySize: Dp,
    tag: String,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    Box(
        modifier =
        Modifier
            // requiredSize, not size: a parent that is too small must overflow rather than
            // squeeze the key into an oval.
            .requiredSize(keySize)
            .glassFill(CircleShape)
            .clickable(role = Role.Button) { onClick() }
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

/** A 28sp digit on a 72dp key, tracked -1.4sp. */
private const val DIGIT_TO_KEY = 28f / 72f
private const val LETTER_SPACING_TO_DIGIT = -1.4f / 28f

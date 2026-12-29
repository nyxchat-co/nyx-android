package com.nyx.nyxchat.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.security.ProtectedSurface
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.NyxTheme

/**
 * A whole PIN screen: [title] and [subtitle] on top, the six dots, the status line and the keypad.
 *
 * Every screen that asks for a PIN (login, PIN setup, change PIN, duress PIN, the step-up prompt)
 * is this body, so the title, the dots and the keys sit in the same place on all of them and take
 * their sizes from [Dimensions] and [pinKeypadMetrics]. The callers add only their background and
 * the insets of their window.
 *
 * Stateless: [enteredPin] and every key come through the arguments, so each screen keeps its own
 * rules over the same input. There is no button: each screen checks the PIN at the sixth digit.
 *
 * [topBar] is a touch-target-high row above the title (a [PinBackButton]); a screen that cannot be
 * left has no such row, and its keys get the room. The status line sits midway between the input and the keys and shows [errorMessage] while
 * [isError], else [statusMessage]; its slot has the same height with or without a message.
 *
 * The keys are sized from the window and from which rows the screen has, never from the length of
 * its title or subtitle, so screens with the same rows have the same keys. On a short
 * window (a phone turned sideways) they shrink to their touch-target floor, and the whole column
 * scrolls past that or when a header outgrows its budget, so every key stays reachable. It runs at most [Dimensions.contentMaxWidth] wide, centred.
 */
@Composable
fun PinEntryBody(
    title: String,
    subtitle: String,
    enteredPin: String,
    isError: Boolean,
    onDigitPressed: (String) -> Unit,
    onBackspacePressed: () -> Unit,
    modifier: Modifier = Modifier,
    inputModifier: Modifier = Modifier,
    topBar: (@Composable () -> Unit)? = null,
    statusMessage: String? = null,
    errorMessage: String? = null,
    onFingerprintClick: (() -> Unit)? = null,
) {
    // The keypad takes what the window leaves after a fixed header budget, the status line and
    // the rows the screen has. It shrinks to its smallest, and past that the column scrolls.
    var statusHeightPx by remember { mutableIntStateOf(0) }
    ProtectedSurface(hidesFromAccessibility = true)

    BoxWithConstraints(
        modifier = modifier
            .imePadding()
            .padding(horizontal = Dimensions.pinScreenGutter),
        contentAlignment = Alignment.TopCenter,
    ) {
        val viewportHeight = maxHeight
        val statusHeight = with(LocalDensity.current) { statusHeightPx.toDp() }
        val reservedHeight = pinHeaderBudget(hasTopBar = topBar != null) + statusHeight + Dimensions.pinScreenBottomPadding
        val keypadMaxHeight = (viewportHeight - reservedHeight).coerceAtLeast(pinKeypadMinHeight())

        // heightIn(min): a weighted child of a scrolling column gets the minimum as its space, so
        // the status line still sits midway when everything fits.
        Column(
            modifier = Modifier
                .widthIn(max = Dimensions.contentMaxWidth)
                .fillMaxWidth()
                .heightIn(min = viewportHeight)
                .verticalScroll(rememberScrollState()),
        ) {
            PinHeader(title = title, subtitle = subtitle, topBar = topBar)

            // The dots sit a little above the middle between the subtitle and the keys, so the status
            // line, centred in the larger space below them, has room.
            Spacer(modifier = Modifier.weight(DOTS_ABOVE_WEIGHT))
            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                PinIndicators(currentPin = enteredPin, isError = isError, modifier = inputModifier)
            }
            Box(modifier = Modifier.weight(2f - DOTS_ABOVE_WEIGHT).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Box(modifier = Modifier.onSizeChanged { statusHeightPx = it.height }) {
                    PinStatusSlot(isError = isError, errorMessage = errorMessage, statusMessage = statusMessage)
                }
            }

            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = Dimensions.pinScreenBottomPadding),
                    contentAlignment = Alignment.Center,
                ) {
                    PinKeyboard(
                        onKeyPress = onDigitPressed,
                        onBackspace = onBackspacePressed,
                        onFingerprintClick = onFingerprintClick,
                        modifier = Modifier.heightIn(max = keypadMaxHeight),
                    )
                }
            }
        }
    }
}

/** The back arrow in the top bar of every PIN screen that can be left. */
@Composable
fun PinBackButton(onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.semantics { role = Role.Button }) {
        NyxIcon(
            glyph = NyxIcons.ChevronLeft,
            contentDescription = stringResource(R.string.settings_content_desc_back),
            modifier = Modifier.size(Dimensions.iconSizeMedium),
            tint = MaterialTheme.colorScheme.onBackground,
        )
    }
}

/** The head of a PIN screen: the [topBar] row when there is one, then [title] and [subtitle]. */
@Composable
internal fun PinHeader(
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    topBar: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = Dimensions.pinScreenTopPadding),
    ) {
        if (topBar != null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = Dimensions.minTouchTarget),
                contentAlignment = Alignment.CenterStart,
            ) {
                topBar()
            }
        }
        val titleStyle = MaterialTheme.typography.displayMedium
        BasicText(
            text = title,
            style = titleStyle.copy(color = MaterialTheme.colorScheme.onBackground),
            maxLines = 1,
            autoSize = TextAutoSize.StepBased(
                minFontSize = titleStyle.fontSize * TITLE_MIN_SCALE,
                maxFontSize = titleStyle.fontSize,
            ),
        )
        Spacer(modifier = Modifier.height(Dimensions.pinTitleSubtitleGap))
        Text(
            text = subtitle,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = MUTED_ALPHA),
        )
    }
}

/** The row of dots. */
private val PIN_INPUT_BUDGET = PIN_INPUT_HEIGHT_DP.dp

private const val HEADER_TITLE_LINES = 2
private const val HEADER_SUBTITLE_LINES = 2

/**
 * The height [PinHeader] and the input take on a screen with a two-line title and a two-line
 * subtitle, with the top bar row when [hasTopBar] and the least room above the input, which is
 * what the keypad sizes itself against.
 * A header taller than this scrolls instead of shrinking the keys.
 */
@Composable
private fun pinHeaderBudget(hasTopBar: Boolean): Dp {
    val typography = MaterialTheme.typography
    val topBar = if (hasTopBar) Dimensions.minTouchTarget else 0.dp
    return with(LocalDensity.current) {
        Dimensions.pinScreenTopPadding + topBar +
            typography.displayMedium.lineHeight.toDp() * HEADER_TITLE_LINES + Dimensions.pinTitleSubtitleGap +
            typography.titleSmall.lineHeight.toDp() * HEADER_SUBTITLE_LINES + Dimensions.pinSubtitleInputGap +
            PIN_INPUT_BUDGET
    }
}

/** The smallest the one-line title shrinks to, as a share of its style size. */
private const val TITLE_MIN_SCALE = 0.7f

/** Share of the free height above the dots; the rest of 2 lies below them, around the status line. */
private const val DOTS_ABOVE_WEIGHT = 0.7f

/** Muted opacity shared by the subtitle and the status line. */
private const val MUTED_ALPHA = 0.75f

/** The status line is one line, cut with an ellipsis if a translation is too long; the slot is one line tall. */
private const val STATUS_MAX_LINES = 1

/**
 * The line under the input: the rejection reason or a status such as "confirm your pin".
 *
 * The slot has the same height whether it shows a message or not, so the keypad below it neither
 * moves nor resizes when a message appears or goes. The height is [STATUS_MAX_LINES] line of the
 * status style, read in sp so it follows the font scale.
 */
@Composable
private fun PinStatusSlot(
    isError: Boolean,
    errorMessage: String?,
    statusMessage: String?,
) {
    val style = MaterialTheme.typography.bodySmall
    val slotHeight = with(LocalDensity.current) { style.lineHeight.toDp() * STATUS_MAX_LINES }
    val color = MaterialTheme.colorScheme.onBackground.copy(alpha = MUTED_ALPHA)

    // Assertive: a rejected PIN has to interrupt, because the digits the user just typed have
    // already been cleared out from under them.
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(slotHeight)
            .semantics { liveRegion = LiveRegionMode.Assertive },
        contentAlignment = Alignment.Center,
    ) {
        if (isError && errorMessage != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                NyxIcon(
                    glyph = NyxIcons.AlertTriangle,
                    // The message beside it says the same thing.
                    contentDescription = null,
                    tint = NyxTheme.colors.errorText,
                    modifier = Modifier.size(Dimensions.iconSizeSmall),
                )
                Spacer(modifier = Modifier.width(Dimensions.spacingSmall))
                Text(
                    text = errorMessage,
                    style = style,
                    color = color,
                    textAlign = TextAlign.Center,
                    maxLines = STATUS_MAX_LINES,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
            }
        } else if (statusMessage != null) {
            Text(
                text = statusMessage,
                style = style,
                color = color,
                textAlign = TextAlign.Center,
                maxLines = STATUS_MAX_LINES,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

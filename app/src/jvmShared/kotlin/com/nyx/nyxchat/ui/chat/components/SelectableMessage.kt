package com.nyx.nyxchat.ui.chat.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.components.GlowCheckmarkDiscSize
import com.nyx.nyxchat.ui.components.GlowCheckmarkFrameSize
import com.nyx.nyxchat.ui.components.SelectionMark
import com.nyx.nyxchat.ui.platform.onSecondaryClick
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.NyxTheme

/**
 * The frame a message row sits in so it can be selected.
 *
 * Outside selection a long press on the row calls [onStart], and a screen reader offers the same as
 * an action. A press that a control inside the row takes (a tile, a quote) does not reach it; a link
 * hands its long press back to the row ([LocalMessageLongPress]).
 * In selection the row is covered by a layer that takes every tap and calls [onToggle], so nothing
 * inside the row is operated while messages are being picked; the layer is a checkbox to a screen
 * reader, and a selected row is tinted, and the row slides over for the app's selection mark at the start edge, or at the
 * end edge with [markAtEnd]. [onMenu], where the row has a menu of its own, takes the press of the secondary button.
 */
@Composable
internal fun SelectableMessage(
    selecting: Boolean,
    selected: Boolean,
    onStart: () -> Unit,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    onDoubleTap: (() -> Unit)? = null,
    onMenu: (() -> Unit)? = null,
    markAtEnd: Boolean = false,
    content: @Composable () -> Unit,
) {
    val selectLabel = stringResource(R.string.chat_message_select_action)
    val menuLabel = stringResource(R.string.chat_more_options)
    val tint = if (selected) NyxTheme.colors.content.copy(alpha = SELECTED_TINT_ALPHA) else Color.Transparent

    val shift by animateDpAsState(
        targetValue = if (selecting) CHECK_SHIFT else 0.dp,
        animationSpec = tween(durationMillis = SHIFT_MS),
        label = "selectionShift",
    )

    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(tint)
            .then(
                if (selecting) {
                    Modifier
                } else {
                    Modifier
                        .pointerInput(onStart) { detectTapGestures(onLongPress = { onStart() }) }
                        .then(if (onDoubleTap != null) Modifier.pointerInput(onDoubleTap) { detectQuickDoubleTap(onDoubleTap) } else Modifier)
                        .onSecondaryClick(onMenu ?: onStart)
                        .semantics {
                            customActions = listOf(
                                CustomAccessibilityAction(selectLabel) {
                                    onStart()
                                    true
                                },
                            )
                            // The desktop's screen readers are offered no custom actions
                            if (onMenu != null) {
                                onLongClick(menuLabel) {
                                    onMenu()
                                    true
                                }
                            }
                        }
                },
            ),
    ) {
        Box(modifier = Modifier.padding(start = if (markAtEnd) 0.dp else shift, end = if (markAtEnd) shift else 0.dp)) {
            CompositionLocalProvider(LocalMessageLongPress provides onStart.takeUnless { selecting }, content = content)
        }
        if (selecting) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .semantics {
                        role = Role.Checkbox
                        this.selected = selected
                    }
                    .clickable(onClick = onToggle),
            )
        }
        AnimatedVisibility(
            visible = selecting,
            modifier = Modifier
                .align(if (markAtEnd) Alignment.CenterEnd else Alignment.CenterStart)
                .padding(horizontal = Dimensions.spacingMedium),
            enter = fadeIn(tween(SHIFT_MS)),
            exit = fadeOut(tween(SHIFT_MS)),
        ) {
            SelectionMark(selected = selected)
        }
    }
}

/**
 * The long press of the row a control sits in, for a control that takes the press as it goes down
 * and so keeps it from the row: a link in the text ([linkLongPress]). Null outside a row and while
 * selecting.
 */
internal val LocalMessageLongPress = compositionLocalOf<(() -> Unit)?> { null }

private const val SELECTED_TINT_ALPHA = 0.08f
private const val SHIFT_MS = 200
private val CHECK_SHIFT = Dimensions.spacingMedium + GlowCheckmarkDiscSize + GlowCheckmarkFrameSize + Dimensions.spacingSmall - Dimensions.contentPaddingHorizontal

/**
 * Calls [onDoubleTap] on the second of two quick taps, and takes the release of that second tap from whatever
 * sits under it, so a long press that follows a tap still reaches the row. It watches on the initial pass and never delays the first tap, so a link, a tile or the
 * image viewer opens at once; only the second tap is spent here, on a link or a tile too.
 */
private suspend fun PointerInputScope.detectQuickDoubleTap(onDoubleTap: () -> Unit) {
    var lastUp = -1L
    var lastPosition = Offset.Zero
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val second = lastUp >= 0 &&
            down.uptimeMillis - lastUp <= viewConfiguration.doubleTapTimeoutMillis &&
            (down.position - lastPosition).getDistance() <= viewConfiguration.touchSlop * DOUBLE_TAP_SLOP_FACTOR
        val up = waitForUpOrCancellation(PointerEventPass.Initial)
        val tapped = up != null &&
            up.uptimeMillis - down.uptimeMillis < viewConfiguration.longPressTimeoutMillis &&
            (up.position - down.position).getDistance() <= viewConfiguration.touchSlop
        when {
            !tapped -> lastUp = -1L
            second -> {
                up?.consume()
                lastUp = -1L
                onDoubleTap()
            }
            else -> {
                lastUp = up!!.uptimeMillis
                lastPosition = up.position
            }
        }
    }
}

private const val DOUBLE_TAP_SLOP_FACTOR = 4f

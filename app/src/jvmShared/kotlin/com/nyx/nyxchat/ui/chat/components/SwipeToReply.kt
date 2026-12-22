package com.nyx.nyxchat.ui.chat.components

import androidx.compose.animation.core.animate
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.offset
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.icons.NyxIcons
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * What every row's swipe shares, made once by the list rather than once per row: the arrow, its
 * tint and the label of the "Reply" action.
 */
@Immutable
internal class SwipeToReplyStyle(val arrow: Painter, val tint: Color, val replyLabel: String)

@Composable
internal fun rememberSwipeToReplyStyle(): SwipeToReplyStyle {
    val arrow = NyxIcons.ArrowBackUp.painter
    val tint = MaterialTheme.colorScheme.onSurface
    val label = stringResource(R.string.chat_reply_action)
    return remember(arrow, tint, label) { SwipeToReplyStyle(arrow, tint, label) }
}

/**
 * Drag a message towards the end of the line (right in LTR, left in RTL) to reply to it.
 *
 * The content follows the finger up to [SwipeToReplyDefaults.MaxDrag] and an arrow fades in behind
 * it. Letting go past [SwipeToReplyDefaults.Threshold] calls [onReply]; the content then springs
 * back either way. A haptic tick marks the moment the drag passes the threshold, so the user feels
 * that letting go now replies.
 *
 * Why a hand-written detector rather than `draggable`: the drag may start on a child that took the
 * press (an attachment tile, the quote), since a tap handler consumes the press and nothing else.
 * What decides is the movement: the detector gives up as soon as a child consumes it, so a voice
 * note's seek track and the album's pager keep their own drags, and a tap never reaches this code.
 * The slop check is horizontal only, so the list's vertical scroll still wins a vertical drag.
 *
 * Also gives the row a "Reply" custom action, which is how TalkBack and Switch Access reach the
 * same thing without a gesture. TalkBack only focuses a node that speaks, so with
 * [mergeDescendants] the row is one focusable node holding the action and its text; a row that
 * keeps its parts separately focusable (an attachment bubble's tiles) passes false and a
 * [description] for the node that holds the action.
 *
 * @param enabled false where a reply cannot be sent (a closed whistle, a group we left, search):
 *   no gesture and no accessibility action.
 */
@Composable
internal fun Modifier.swipeToReply(
    enabled: Boolean,
    onReply: () -> Unit,
    style: SwipeToReplyStyle,
    mergeDescendants: Boolean = true,
    description: String? = null,
): Modifier {
    val density = LocalDensity.current
    val maxPx = with(density) { SwipeToReplyDefaults.MaxDrag.toPx() }
    val thresholdPx = with(density) { SwipeToReplyDefaults.Threshold.toPx() }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    // Towards the end of the line: positive x in LTR, negative in RTL. Only the finger's delta
    // needs it; `offset {}` mirrors by itself under RTL, so the offset below is the plain distance.
    val direction = if (rtl) -1f else 1f

    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val currentOnReply by rememberUpdatedState(onReply)
    // How far the content has moved along the reply direction, 0..maxPx. Read only in the offset
    // and draw lambdas, so a drag redraws and does not recompose.
    var dragPx by remember { mutableFloatStateOf(0f) }
    // The spring-back under way, so a new touch can stop it
    val settle = remember { arrayOfNulls<Job>(1) }
    val replyActions = remember(style.replyLabel) {
        listOf(
            CustomAccessibilityAction(style.replyLabel) {
                currentOnReply()
                true
            },
        )
    }

    return this
        .drawBehind { drawReplyArrow(style.arrow, style.tint, dragPx, thresholdPx, rtl) }
        .pointerInput(enabled, direction, maxPx, thresholdPx) {
            if (!enabled) return@pointerInput
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                settle[0]?.cancel()
                var armed = false
                fun moveBy(delta: Float) {
                    dragPx = (dragPx + delta * direction).coerceIn(0f, maxPx)
                    val past = dragPx >= thresholdPx
                    if (past && !armed) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    armed = past
                }
                // Returns null when a child consumed the movement first. The slop-crossing move is
                // consumed here and not applied, so a child that takes the drag one event later
                // (a seek track) never sees the row jump by the slop first.
                val slop = awaitHorizontalTouchSlopOrCancellation(down.id) { change, _ -> change.consume() }
                if (slop != null) {
                    val completed = horizontalDrag(slop.id) { change ->
                        moveBy(change.positionChange().x)
                        change.consume()
                    }
                    // A gesture the system cancelled replies to nothing
                    if (completed && armed) currentOnReply()
                }
                val from = dragPx
                if (from > 0f) {
                    settle[0] = scope.launch {
                        animate(from, 0f) { value, _ -> dragPx = value }
                    }
                }
            }
        }
        .semantics(mergeDescendants = mergeDescendants) {
            if (enabled) {
                customActions = replyActions
                if (description != null) contentDescription = description
            }
        }
        // After the gesture and semantics, so the detector keeps watching the row where it stood:
        // a detector that moved with the finger would see the finger standing still
        .offset { IntOffset(dragPx.roundToInt(), 0) }
}

/**
 * The arrow, centred in the gap the row has moved away from, so it sits just behind the content's
 * leading edge and travels with it. Fades in over the first [thresholdPx] of the drag.
 */
private fun DrawScope.drawReplyArrow(
    painter: Painter,
    tint: Color,
    dragPx: Float,
    thresholdPx: Float,
    rtl: Boolean,
) {
    val alpha = (dragPx / thresholdPx).coerceIn(0f, 1f)
    if (alpha <= 0f) return
    val side = SwipeToReplyDefaults.ArrowSize.toPx()
    val x = if (rtl) size.width - dragPx / 2f - side / 2f else dragPx / 2f - side / 2f
    translate(left = x, top = (size.height - side) / 2f) {
        with(painter) {
            draw(size = Size(side, side), alpha = alpha, colorFilter = ColorFilter.tint(tint))
        }
    }
}

internal object SwipeToReplyDefaults {
    /** How far the content follows the finger. */
    val MaxDrag = 72.dp

    /** Letting go past this replies. */
    val Threshold = 56.dp

    val ArrowSize = 24.dp
}

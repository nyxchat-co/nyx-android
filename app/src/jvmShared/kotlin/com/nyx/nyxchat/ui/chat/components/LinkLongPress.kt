package com.nyx.nyxchat.ui.chat.components

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextLayoutResult
import com.nyx.nyxchat.ui.chat.LinkDetector
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The link under [position] in a laid-out text, or null. [TextLayoutResult.getOffsetForPosition] gives
 * the nearest gap between characters, which on the right half of a character is the gap after it, so
 * the character is the one on either side of that gap whose box holds the point; a press past the end
 * of a line is in neither.
 */
internal fun linkAt(links: List<LinkDetector.TextLink>, layout: TextLayoutResult, position: Offset): LinkDetector.TextLink? {
    if (links.isEmpty()) return null
    val gap = layout.getOffsetForPosition(position)
    val char = intArrayOf(gap, gap - 1).firstOrNull { it in 0 until layout.layoutInput.text.length && layout.getBoundingBox(it).contains(position) } ?: return null
    return links.firstOrNull { char >= it.start && char < it.end }
}

/**
 * Calls [onLongPress] for a long press that lands on a link, and leaves every other touch alone.
 *
 * A link's own click takes the press as it goes down, so the row around it never sees the press
 * and its long press never fires; and the link opens on the release however long the press was.
 * This watches on the initial pass, before the link sees the touch, and consumes nothing until the
 * press has lasted long enough. Only then it consumes the rest of the gesture, so lifting the finger
 * does not also open the link. A tap, a swipe and a press away from a link pass untouched.
 *
 * @param linkAt the link at a position of the text, asked when a press starts; null for none.
 * @param key what [linkAt] depends on, so the gesture restarts when it changes.
 * @param onLongPress must be stable (remembered), or the gesture restarts with every recomposition.
 */
internal fun Modifier.linkLongPress(
    linkAt: (Offset) -> LinkDetector.TextLink?,
    key: Any,
    onLongPress: () -> Unit,
): Modifier = pointerInput(key, onLongPress) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        if (linkAt(down.position) == null) return@awaitEachGesture
        val liftedOrMoved = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
            while (true) {
                val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id }
                if (change == null || !change.pressed || (change.position - down.position).getDistance() > viewConfiguration.touchSlop) break
            }
            true
        }
        if (liftedOrMoved != null) return@awaitEachGesture
        onLongPress()
        // Eat the rest of the gesture before the link can read its release as a tap
        do {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            event.changes.forEach { it.consume() }
        } while (event.changes.any { it.pressed })
    }
}

package com.nyx.nyxchat.ui.platform

import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput

/**
 * Calls [onClick] when the secondary button goes down on the element, which on the desktop opens what a long press opens
 * on the phone. Declare it after the element's own gestures: the innermost modifier sees the press first and takes it, so
 * a tile inside a message opens its own menu and the message does not.
 */
fun Modifier.onSecondaryClick(onClick: () -> Unit): Modifier = secondaryClicks(onClick) { onClick() }

/** [onSecondaryClick] that also gives the place of the press inside the element. */
fun Modifier.onSecondaryClickAt(onClick: (Offset) -> Unit): Modifier = secondaryClicks(onClick, onClick)

private fun Modifier.secondaryClicks(key: Any, onClick: (Offset) -> Unit): Modifier = pointerInput(key) {
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent()
            val press = event.changes.firstOrNull { it.pressed && !it.previousPressed && !it.isConsumed }
            if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed && press != null) {
                press.consume()
                onClick(press.position)
            }
        }
    }
}

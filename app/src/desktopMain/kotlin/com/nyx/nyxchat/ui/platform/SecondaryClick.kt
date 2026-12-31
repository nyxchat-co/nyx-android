package com.nyx.nyxchat.ui.platform

import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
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

/**
 * Calls [onMenu] on the keys that open the menu of what has the keyboard: the menu key, and Shift+F10. Declare it before the
 * element that takes the focus.
 */
fun Modifier.onMenuKey(onMenu: () -> Unit): Modifier = onKeyEvent { event ->
    val opens = event.type == KeyEventType.KeyDown && (event.key == MenuKey || event.isShiftPressed && event.key == Key.F10)
    if (opens) onMenu()
    opens
}

// Compose names no key for it on the desktop; this is AWT's code
private val MenuKey = Key(java.awt.event.KeyEvent.VK_CONTEXT_MENU)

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

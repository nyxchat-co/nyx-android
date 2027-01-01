package com.nyx.nyxchat.desktop.window

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowState
import com.nyx.nyxchat.ui.window.HeaderHeight

/**
 * A double click on a free place of the headers lets the window fill the screen, and another one gives it its size back, as the
 * title bar of other windows on macOS does. A click that a button, a name or a field takes does not count.
 */
internal fun Modifier.zoomByHeader(window: WindowState): Modifier = pointerInput(window) {
    awaitEachGesture {
        val first = awaitFirstDown()
        if (first.position.y >= HeaderHeight.toPx() || !currentEvent.buttons.isPrimaryPressed) return@awaitEachGesture
        // Taken now: if macOS has zoomed the window by the end of the click itself, this asks for the same and not for the way back
        val wanted = if (window.placement == WindowPlacement.Floating) WindowPlacement.Maximized else WindowPlacement.Floating
        waitForUpOrCancellation() ?: return@awaitEachGesture
        val second = withTimeoutOrNull(viewConfiguration.doubleTapTimeoutMillis) { awaitFirstDown() } ?: return@awaitEachGesture
        if ((second.position - first.position).getDistance() > viewConfiguration.touchSlop || !currentEvent.buttons.isPrimaryPressed) return@awaitEachGesture
        if (waitForUpOrCancellation() != null) window.placement = wanted
    }
}

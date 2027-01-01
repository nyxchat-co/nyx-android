package com.nyx.nyxchat.desktop

import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.WindowState
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.setup.SetupWindowHeight
import com.nyx.nyxchat.ui.setup.SetupWindowWidth
import java.awt.Dimension
import java.awt.GraphicsEnvironment
import javax.swing.JFrame

private val SmallWindowRoutes = setOf(
    Destinations.LOGIN,
    Destinations.WELCOME,
    Destinations.PIN_CODE_SET_UP,
    Destinations.PRIVACY_LEVEL_SETUP,
    Destinations.APPEARANCE_SETUP,
    Destinations.LINK_JOIN,
)

/** Whether [route] stands in the small window: a step of the setup, or the lock screen, which every lock starts the app with. */
internal fun hasSmallWindow(route: String): Boolean = route in SmallWindowRoutes

/** The room the window buttons of macOS take at the top of the window, where the content reaches under the title bar. */
internal val MacTitleBarHeight = 36.dp

/** The size the window opens with, never more than the [screen] has free: a centred window that is taller hides its own title bar. */
internal fun windowSize(small: Boolean, screen: DpSize = freeScreen()): DpSize {
    val wanted = if (small) DpSize(SetupWindowWidth, SetupWindowHeight) else DpSize(1180.dp, 800.dp)
    return DpSize(minOf(wanted.width, screen.width), minOf(wanted.height, screen.height))
}

/** The main screen without its task bar, dock and menu bar. */
private fun freeScreen(): DpSize {
    val bounds = GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds
    return DpSize(bounds.width.dp, bounds.height.dp)
}

/** Puts the least size of the window in its [small] form or the full one and, on macOS, its content under the title bar. */
internal fun JFrame.applyForm(small: Boolean, mac: Boolean) {
    minimumSize = if (small) Dimension(SetupWindowWidth.value.toInt(), SetupWindowHeight.value.toInt()) else Dimension(420, 560)
    if (!mac) return
    rootPane.putClientProperty("apple.awt.fullWindowContent", true)
    rootPane.putClientProperty("apple.awt.transparentTitleBar", true)
    rootPane.putClientProperty("apple.awt.windowTitleVisible", false)
}

/** Gives the window the size of its new form, in the middle of the screen. */
internal fun WindowState.resizeFor(small: Boolean) {
    placement = WindowPlacement.Floating
    size = windowSize(small)
    position = WindowPosition(Alignment.Center)
}

/** Moves what is there down by [inset], and takes no room while there is nothing. */
internal fun Modifier.insetTopWhenShown(inset: Dp): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    val top = if (placeable.height > 0) inset.roundToPx() else 0
    layout(placeable.width, placeable.height + top) { placeable.place(0, top) }
}

package com.nyx.nyxchat.ui.components

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity

/**
 * Lays the bar out as tall as the system navigation bar under the screen, while the parent sees it
 * without that strip. The bar's own bottom padding of that height keeps its content above the
 * gesture handle, and its glass runs on to the screen's edge. Nothing above may clip.
 */
fun Modifier.reachNavigationBar(): Modifier = composed {
    val inset = WindowInsets.navigationBars.getBottom(LocalDensity.current)
    layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        layout(placeable.width, (placeable.height - inset).coerceAtLeast(0)) { placeable.place(0, 0) }
    }
}

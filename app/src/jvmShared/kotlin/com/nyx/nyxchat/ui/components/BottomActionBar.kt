package com.nyx.nyxchat.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.ui.theme.Dimensions

/**
 * The bottom action of a screen, where every screen with a main button puts it: full width with
 * the [Dimensions.bottomActionHorizontal] side margins and [Dimensions.bottomActionBottom] above
 * the navigation bar. The app Scaffold already pads the system bars, so the only inset added
 * here is the keyboard: [imePadding] rides it with the keyboard animation, and with the keyboard
 * closed the bar is back at the same spot. Put the primary button inside with `fillMaxWidth = true`
 * and `ButtonSize.Large`.
 */
@Composable
fun BottomActionBar(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier.bottomAction(),
        verticalArrangement = Arrangement.spacedBy(20.dp),
        content = content,
    )
}

/**
 * Where a lone bottom button sits, with no bar around it: full width inside the
 * [Dimensions.bottomActionHorizontal] side margins, [Dimensions.bottomActionBottom] above the
 * navigation bar, riding the keyboard. A [BottomActionBar] only stacks several items at this spot.
 * [onAreaSize] reports the button with its margins, keyboard left out: the room content that
 * scrolls under the button leaves at its end.
 */
fun Modifier.bottomAction(onAreaSize: ((IntSize) -> Unit)? = null): Modifier = fillMaxWidth()
    .imePadding()
    .then(if (onAreaSize != null) Modifier.onSizeChanged(onAreaSize) else Modifier)
    .padding(
        start = Dimensions.bottomActionHorizontal,
        end = Dimensions.bottomActionHorizontal,
        top = Dimensions.sectionGap,
        bottom = Dimensions.bottomActionBottom,
    )

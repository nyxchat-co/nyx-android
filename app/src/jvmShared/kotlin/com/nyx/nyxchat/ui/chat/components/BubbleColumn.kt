package com.nyx.nyxchat.ui.chat.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth

private object BubbleWide

/** Makes a child of [BubbleColumn] as wide as the bubble's content. */
internal fun Modifier.bubbleWide(): Modifier = layoutId(BubbleWide)

/**
 * The column inside a message bubble. It is as wide as its widest child, and a [bubbleWide] child, the
 * quote of a reply, then takes that whole width. `fillMaxWidth` on the quote would stretch the
 * bubble itself to its largest size instead. Children are measured once, so pictures and other
 * content without intrinsic sizes are fine; only a [bubbleWide] child is asked for its intrinsic width.
 */
@Composable
internal fun BubbleColumn(
    modifier: Modifier = Modifier,
    horizontalAlignment: Alignment.Horizontal = Alignment.Start,
    content: @Composable () -> Unit,
) {
    Layout(content = content, modifier = modifier) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val placeables = arrayOfNulls<Placeable>(measurables.size)
        var width = constraints.minWidth
        measurables.forEachIndexed { index, measurable ->
            width = if (measurable.layoutId === BubbleWide) {
                maxOf(width, measurable.maxIntrinsicWidth(loose.maxHeight))
            } else {
                val placeable = measurable.measure(loose)
                placeables[index] = placeable
                maxOf(width, placeable.width)
            }
        }
        width = constraints.constrainWidth(width)
        measurables.forEachIndexed { index, measurable ->
            if (placeables[index] == null) placeables[index] = measurable.measure(loose.copy(minWidth = width, maxWidth = width))
        }
        layout(width, constraints.constrainHeight(placeables.sumOf { it?.height ?: 0 })) {
            var y = 0
            placeables.forEach { placeable ->
                if (placeable != null) {
                    placeable.place(horizontalAlignment.align(placeable.width, width, layoutDirection), y)
                    y += placeable.height
                }
            }
        }
    }
}

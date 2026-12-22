package com.nyx.nyxchat.ui.chats

import androidx.compose.animation.core.animate
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Velocity
import kotlin.math.roundToInt

/**
 * How far the filter row of the chat list is pulled in, from 0 (hidden) to 1 (open).
 *
 * Pulling the list down while it sits at its top reveals the row, following the finger; scrolling it up hides
 * the row again. When the finger lifts the row settles open past half, closed otherwise. A fling that runs the
 * list up to its top leaves the row alone: only a drag opens it.
 */
internal class FilterReveal(initial: Float = 0f) : NestedScrollConnection {
    var fraction by mutableFloatStateOf(initial)
        private set

    val hidden by derivedStateOf { fraction == 0f }

    /** Set while the row has to stay as it is: a filter is chosen, a screen reader is on, or the list has no row. */
    var locked = false

    var animated = true

    /** Height of the row fully open, in pixels; zero until it is measured. */
    var rowHeight = 0

    fun open() {
        fraction = 1f
    }

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (locked || source != NestedScrollSource.UserInput || available.y >= 0f) return Offset.Zero
        return Offset(0f, move(available.y))
    }

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (locked || source != NestedScrollSource.UserInput || available.y <= 0f) return Offset.Zero
        return Offset(0f, move(available.y))
    }

    override suspend fun onPreFling(available: Velocity): Velocity {
        val target = if (available.y >= 0f && fraction > 0.5f) 1f else 0f
        if (!locked && fraction != target) {
            if (animated) animate(fraction, target) { value, _ -> fraction = value } else fraction = target
        }
        return Velocity.Zero
    }

    /** Moves the row by [delta] pixels and returns how much of it the row took. */
    private fun move(delta: Float): Float {
        if (rowHeight == 0) return 0f
        val before = fraction
        fraction = (before + delta / rowHeight).coerceIn(0f, 1f)
        return (fraction - before) * rowHeight
    }

    companion object {
        val Saver = Saver<FilterReveal, Float>(save = { it.fraction }, restore = { FilterReveal(it) })
    }
}

/**
 * Lets the row take only the part of its height that [reveal] has pulled in, so the list below follows it.
 * While the row is hidden its chips are out of reach of a screen reader and of the keyboard focus.
 */
internal fun Modifier.filterReveal(reveal: FilterReveal, locked: Boolean): Modifier = this
    .then(if (!locked && reveal.hidden) Modifier.clearAndSetSemantics {}.focusProperties { canFocus = false } else Modifier)
    .clipToBounds()
    .layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        reveal.rowHeight = placeable.height
        val shown = (placeable.height * if (locked) 1f else reveal.fraction).roundToInt()
        layout(placeable.width, shown) { placeable.placeRelative(0, shown - placeable.height) }
    }

package com.nyx.nyxchat.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalScrollbarStyle
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.v2.ScrollbarAdapter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.ui.theme.NyxTheme
import kotlinx.coroutines.delay

internal const val SCROLLBAR_TAG = "scrollbar"

private const val LINGER_MS = 800L
private const val FADE_MS = 250

/** Lays a thin scrollbar over a list's right edge, shown while it scrolls or the pointer is over it, then faded out. */
@Composable
fun ScrollbarOverlay(state: LazyListState, modifier: Modifier = Modifier, content: @Composable () -> Unit) = ScrollbarHost(state, rememberScrollbarAdapter(state), modifier, content)

@Composable
fun ScrollbarOverlay(state: ScrollState, modifier: Modifier = Modifier, content: @Composable () -> Unit) = ScrollbarHost(state, rememberScrollbarAdapter(state), modifier, content)

@Composable
private fun ScrollbarHost(state: ScrollableState, adapter: ScrollbarAdapter, modifier: Modifier, content: @Composable () -> Unit) {
    val hover = remember { MutableInteractionSource() }
    val hovered by hover.collectIsHoveredAsState()
    val active = (state.canScrollBackward || state.canScrollForward) && (state.isScrollInProgress || hovered)
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(active) {
        if (!active) delay(LINGER_MS)
        shown = active
    }
    val alpha by animateFloatAsState(if (shown) 1f else 0f, tween(FADE_MS))
    val color = NyxTheme.colors.contentSecondary
    val style = LocalScrollbarStyle.current.copy(
        thickness = 6.dp,
        shape = RoundedCornerShape(3.dp),
        unhoverColor = color,
        hoverColor = color,
    )
    Box(modifier.hoverable(hover), propagateMinConstraints = true) {
        content()
        if (alpha > 0f) {
            CompositionLocalProvider(LocalScrollbarStyle provides style) {
                // In a box of its own: the least width the list is given would stretch the bar over it
                Box(Modifier.matchParentSize()) {
                    VerticalScrollbar(
                        adapter = adapter,
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .fillMaxHeight()
                            .graphicsLayer { this.alpha = alpha }
                            .testTag(SCROLLBAR_TAG),
                    )
                }
            }
        }
    }
}

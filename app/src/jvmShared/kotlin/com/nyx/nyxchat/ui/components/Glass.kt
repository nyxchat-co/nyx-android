package com.nyx.nyxchat.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.ui.theme.NyxTheme
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState

/** The blur source of a [GlassScene] and the window it belongs to. */
@Immutable
class GlassHaze internal constructor(internal val state: HazeState, internal val window: Any)

/**
 * The blur the glass in this scope frosts, or null where none can: inside a [GlassBackdrop], in a
 * Dialog or Popup window, or outside any [GlassScene].
 */
val LocalGlassHaze = staticCompositionLocalOf<GlassHaze?> { null }

/** The tone of a [grayFill]. */
enum class GrayTone(internal val alpha: Float) {
    /** A button that is not the main action. */
    Button(0.25f),

    /** A surface or a disabled control that stays quiet. */
    Muted(0.12f),
}

private val GlassRimWidth = 0.5.dp
private const val GLASS_FILL_ALPHA = 0.05f
private const val GLASS_BASE_ALPHA = 0.92f
private val GlassBlurStyle = HazeStyle(tints = emptyList(), noiseFactor = 0f)

/**
 * Blurs whatever [state] captured behind this node. Clip the node first to cut the blur to a
 * shape. The opaque colour under it comes from the theme's `LocalHazeStyle`.
 */
fun Modifier.glassBlur(state: HazeState): Modifier = hazeEffect(state, GlassBlurStyle)

/**
 * Frosts what the glass in [content] floats over: it provides the [HazeState] that
 * [GlassBackdrop] registers its content on. Overlays in [content] (a button, a bar, a pill) blur
 * that backdrop with no further wiring.
 */
@Composable
fun GlassScene(content: @Composable () -> Unit) {
    GlassOver(rememberGlassHaze(), content)
}

/** A blur source for glass inside a [GlassBackdrop]: what it floats over goes on it with [glassGround]. */
@Composable
fun rememberGlassHaze(): GlassHaze {
    val state = rememberHazeState()
    val window = windowToken()
    return remember(state, window) { GlassHaze(state, window) }
}

/** Glass in [content] blurs what [haze] holds, also inside a [GlassBackdrop]. */
@Composable
fun GlassOver(haze: GlassHaze, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalGlassHaze provides haze, content = content)
}

/** Records this node as a layer of what the glass of [haze] blurs; a higher [layer] lies over a lower one. */
fun Modifier.glassGround(haze: GlassHaze, layer: Float = 0f): Modifier = hazeSource(haze.state, zIndex = layer)

/**
 * The content of a [GlassScene] that its overlays blur. Glass inside it gets no blur of its own,
 * since Haze never lets a node blur the source it sits in, and is painted on an opaque base. A
 * source records every frame, so pass [recording] false while nothing blurs it.
 */
@Composable
fun GlassBackdrop(modifier: Modifier = Modifier, recording: Boolean = true, content: @Composable BoxScope.() -> Unit) {
    val haze = LocalGlassHaze.current
    Box(
        modifier = if (haze != null && recording) modifier.hazeSource(haze.state) else modifier,
        propagateMinConstraints = true,
    ) {
        CompositionLocalProvider(LocalGlassHaze provides null) { content() }
    }
}

/** Glass in [content] is painted on its opaque base while [active], for a node that scales or moves. */
@Composable
fun GlassStill(active: Boolean = true, content: @Composable () -> Unit) {
    val haze = LocalGlassHaze.current
    CompositionLocalProvider(LocalGlassHaze provides if (active) null else haze, content = content)
}

@Composable
private fun Modifier.frost(shape: Shape): Modifier {
    val window = windowToken()
    val haze = LocalGlassHaze.current?.takeIf { it.window === window }
    val base = NyxTheme.colors.background.copy(alpha = GLASS_BASE_ALPHA)
    return clip(shape).then(if (haze != null) Modifier.glassBlur(haze.state) else Modifier.background(base))
}

/**
 * The ring of a glass button, badge or mark: the frosted backdrop under the accent gradient and a
 * hairline rim. The caller pads the content in and fills it with `content`.
 */
@Composable
fun Modifier.glassRing(shape: Shape): Modifier = frost(shape)
    .background(NyxTheme.colors.accentBrush, shape)
    .border(GlassRimWidth, NyxTheme.colors.glassRim, shape)

/**
 * A frosted surface with a faint `content` tint, and the hairline rim unless [rim] is false. The
 * rim takes [rimBrush] in place of the theme's when one is given, and has no bottom edge when
 * [bottomRim] is false.
 */
@Composable
fun Modifier.glassFill(shape: Shape, rim: Boolean = true, rimBrush: Brush? = null, bottomRim: Boolean = true): Modifier = frost(shape)
    .background(NyxTheme.colors.content.copy(alpha = GLASS_FILL_ALPHA), shape)
    .then(
        when {
            !rim -> Modifier
            bottomRim -> Modifier.border(GlassRimWidth, rimBrush ?: NyxTheme.colors.glassRim, shape)
            else -> Modifier.rimWithoutBottom(shape, rimBrush ?: NyxTheme.colors.glassRim)
        },
    )

/** The panel of a sheet or a menu that stands on a blurred window: it needs no frost of its own. */
@Composable
fun Modifier.sheetPanel(shape: Shape): Modifier = clip(shape)
    .background(NyxTheme.colors.sheetGlass)
    .border(GlassRimWidth, NyxTheme.colors.glassRim, shape)

/** The hairline rim of [shape] on its top and sides only: the bottom edge is left to the caller. */
private fun Modifier.rimWithoutBottom(shape: Shape, brush: Brush): Modifier = drawWithContent {
    drawContent()
    val width = GlassRimWidth.toPx()
    clipRect(bottom = size.height - width) {
        drawOutline(shape.createOutline(size, layoutDirection, this), brush, style = Stroke(width * 2))
    }
}

/** A flat solid gray surface: what it floats over never shows through. */
@Composable
fun Modifier.grayFill(shape: Shape, tone: GrayTone): Modifier = background(NyxTheme.colors.run { solid(content, tone.alpha) }, shape)

package com.nyx.nyxchat.ui.icons

import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.vector.toPath
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.ui.theme.GlyphInk
import com.nyx.nyxchat.ui.theme.NyxTheme
import kotlin.math.min

private const val GRID = 24f
private val StrokeWidth = 1.25.dp

/**
 * A Tabler glyph on a 24 unit grid. It paints through its own [Painter] instead of an
 * ImageVector because a vector's stroke grows and shrinks with the size it is drawn at, while the
 * design keeps every outline at 1.25 dp whatever the icon size. A filled glyph may carry
 * [strokePathData], drawn over the fill at that same constant width. A glyph may carry
 * [accentPathData], filled with the theme accent whatever the tint of the rest.
 */
@Immutable
class NyxGlyph internal constructor(
    internal val pathData: List<String>,
    private val filled: Boolean,
    private val mirrorsInRtl: Boolean,
    internal val strokePathData: List<String> = emptyList(),
    private val accentPathData: List<String> = emptyList(),
) {
    internal val hasAccent: Boolean get() = accentPathData.isNotEmpty()

    /** For the few places that draw into a canvas instead of composing an icon. */
    internal val painter: Painter by lazy {
        GlyphPainter(pathOf(pathData), filled, mirrorsInRtl, pathOf(strokePathData), pathOf(accentPathData), Color.Unspecified)
    }

    internal fun painter(accent: Color): Painter = GlyphPainter(pathOf(pathData), filled, mirrorsInRtl, pathOf(strokePathData), pathOf(accentPathData), accent)
}

private fun pathOf(pathData: List<String>) = Path().apply {
    pathData.forEach { addPath(PathParser().parsePathString(it).toPath()) }
}

@Composable
fun NyxIcon(
    glyph: NyxGlyph,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
) {
    val accent = NyxTheme.colors.accent.let { if (tint.isSpecified) it.copy(alpha = it.alpha * tint.alpha) else it }
    val painter = if (glyph.hasAccent) remember(glyph, accent) { glyph.painter(accent) } else glyph.painter
    Icon(painter = painter, contentDescription = contentDescription, modifier = modifier, tint = tint)
}

private class GlyphPainter(
    private val path: Path,
    private val filled: Boolean,
    private val mirrorsInRtl: Boolean,
    private val strokePath: Path,
    private val accentPath: Path,
    private val accent: Color,
) : Painter() {
    private var alpha = 1f
    private var colorFilter: ColorFilter? = null

    override val intrinsicSize: Size = Size.Unspecified

    override fun applyAlpha(alpha: Float): Boolean {
        this.alpha = alpha
        return true
    }

    override fun applyColorFilter(colorFilter: ColorFilter?): Boolean {
        this.colorFilter = colorFilter
        return true
    }

    override fun DrawScope.onDraw() {
        val side = min(size.width, size.height)
        val unit = side / GRID
        val mirrored = mirrorsInRtl && layoutDirection == LayoutDirection.Rtl
        withTransform({
            if (mirrored) {
                translate(left = size.width)
                scale(-unit, unit, Offset.Zero)
            } else {
                scale(unit, unit, Offset.Zero)
            }
        }) {
            val stroke = Stroke(width = StrokeWidth.toPx() / unit, cap = StrokeCap.Round, join = StrokeJoin.Round)
            drawPath(path = path, color = GlyphInk, alpha = alpha, style = if (filled) Fill else stroke, colorFilter = colorFilter)
            if (!strokePath.isEmpty) {
                drawPath(path = strokePath, color = GlyphInk, alpha = alpha, style = stroke, colorFilter = colorFilter)
            }
            if (accent.isSpecified && !accentPath.isEmpty) {
                drawPath(path = accentPath, color = accent, alpha = alpha, style = Fill)
            }
        }
    }
}

internal fun outline(vararg pathData: String, mirrorsInRtl: Boolean = false) = NyxGlyph(pathData.toList(), filled = false, mirrorsInRtl = mirrorsInRtl)

internal fun filled(vararg pathData: String, mirrorsInRtl: Boolean = false) = NyxGlyph(pathData.toList(), filled = true, mirrorsInRtl = mirrorsInRtl)

/** A filled glyph with strokes over it: [fill] is filled, [stroke] is drawn at the outline width. */
internal fun filledWithStroke(fill: List<String>, stroke: List<String>, mirrorsInRtl: Boolean = false) = NyxGlyph(fill, filled = true, mirrorsInRtl = mirrorsInRtl, strokePathData = stroke)

/** An outline glyph with [accent] filled in the theme accent over it, whatever the tint of [outline]. */
internal fun outlineWithAccent(outline: List<String>, accent: String, mirrorsInRtl: Boolean = false) = NyxGlyph(outline, filled = false, mirrorsInRtl = mirrorsInRtl, accentPathData = listOf(accent))

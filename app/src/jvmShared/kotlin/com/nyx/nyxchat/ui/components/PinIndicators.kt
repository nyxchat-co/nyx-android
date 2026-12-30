package com.nyx.nyxchat.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.CornerRounding
import androidx.graphics.shapes.RoundedPolygon
import androidx.graphics.shapes.star
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.platform.rememberAnimatorDurationScale
import com.nyx.nyxchat.ui.theme.NyxTheme
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/** How many dots the PIN row draws. The PIN length the app enforces everywhere. */
const val PIN_INDICATOR_COUNT = 6

/**
 * Digits to report as entered.
 *
 * Clamped to [indicatorCount] so a draft longer than the row (possible for a frame while a
 * keypress and a validation race) never announces "7 of 6", and a negative length is impossible
 * to reach but cheap to rule out.
 */
fun enteredPinDigitCount(currentPin: String, indicatorCount: Int = PIN_INDICATOR_COUNT): Int = currentPin.length.coerceIn(0, indicatorCount)

/**
 * The stars a digit can burst out of before settling into the filled asterisk. All share [STAR_OUTER_RADIUS];
 * few points mean a deeper, rounder star, many points a shallower one, so a 12-point star still
 * reads as a star at this size. The same numbers drive the iOS app.
 */
internal enum class PinStar(val points: Int, val innerRadius: Float, val rounding: Float) {
    Four(4, 8f, 4.5f),
    Five(5, 8.5f, 4f),
    Six(6, 9.5f, 3.4f),
    Seven(7, 10.2f, 3f),
    Eight(8, 10.8f, 2.6f),
    Ten(10, 11.6f, 2f),
    Twelve(12, 12.2f, 1.6f),
}

/** A random star other than [previous]. Takes no digit: what was typed must not show on screen. */
internal fun nextPinStar(previous: PinStar?, random: Random = Random): PinStar = PinStar.entries.filter { it != previous }.random(random)

/**
 * Keeps [stars] in step with the [enteredCount] digits: a slot that lost its digit forgets its
 * star, and a slot that just got one draws a new star different from the slot before it.
 */
internal fun assignPinStars(stars: Array<PinStar?>, enteredCount: Int, random: Random = Random) {
    for (index in stars.indices) {
        stars[index] = when {
            index >= enteredCount -> null
            else -> stars[index] ?: nextPinStar(stars.getOrNull(index - 1), random)
        }
    }
}

/** True when the user turned system animations off (animator duration scale 0). */
internal fun isMotionReduced(animatorDurationScale: Float): Boolean = animatorDurationScale == 0f

/** Whether the system has animations turned off. */
@Composable
internal fun rememberMotionReduced(): Boolean = isMotionReduced(rememberAnimatorDurationScale())

// Geometry is in shape units: the shapes are drawn in a SHAPE_UNITS square that is stretched over
// the 40dp cell, so one unit is 4/3 dp. The asterisk, filled or hollow, is 20dp across; its hollow
// form has a 2dp line.
private const val SHAPE_UNITS = 30f
private const val ASTERISK_RADIUS = 7.5f
private const val ASTERISK_ARM_HALF_WIDTH = 2f
private const val ASTERISK_ARMS = 6
private const val RING_STROKE = 1.5f
private const val OUTLINE_SAMPLES = 96
internal const val STAR_OUTER_RADIUS = 14.5f

/** The side of a slot in dp. The PIN screens budget [PIN_INPUT_HEIGHT_DP] for the row. */
private const val CELL_DP = 40
private val CellSize = CELL_DP.dp
private const val CELL_GAP_DP = 12f
private val CellGap = CELL_GAP_DP.dp
private val RowVerticalPadding = 4.dp

/** The height the PIN screens budget for the row: the cell plus its vertical padding. */
internal const val PIN_INPUT_HEIGHT_DP = CELL_DP + 8

private const val POP_END_MILLIS = 67f

/** How long a dot takes to fill; a screen that changes step on the last digit waits this long first. */
const val PIN_DOT_FILL_MILLIS = 350L
private const val SETTLE_END_MILLIS = PIN_DOT_FILL_MILLIS.toFloat()
private const val SHAPE_SETTLED_SCALE = 0.25f
private const val BLOB_SCALE = 0.93f

private const val SHRINK_END_MILLIS = 150f
private const val DELETE_END_MILLIS = 350f
private const val FILL_SHRUNK_SCALE = 0.43f
private const val RING_SHRUNK_SCALE = 0.65f

internal const val CLEAR_STAGGER_MILLIS = 33L

private val ShapeSettleEasing = CubicBezierEasing(0.7f, 0f, 0.6f, 1f)
private val BlobMorphEasing = CubicBezierEasing(0.3f, 0f, 0.8f, 1f)

/**
 * The asterisk of both states, six arms with half-circle ends and the first one pointing up, as one
 * polygon so the stars can morph into it. Each arm end is two corners a half width either side of
 * the axis at the full reach, rounded by the half width so together they make the half circle; each
 * valley is where neighbouring arm edges meet, twice the half width from the centre, left sharp.
 * Built the way the library draws, with its first vertex pointing right.
 */
private fun asteriskPolygon(): RoundedPolygon {
    val vertices = FloatArray(ASTERISK_ARMS * 3 * 2)
    val rounding = ArrayList<CornerRounding>()
    var next = 0
    fun add(x: Float, y: Float, corner: CornerRounding) {
        vertices[next++] = x
        vertices[next++] = y
        rounding.add(corner)
    }
    val end = CornerRounding(ASTERISK_ARM_HALF_WIDTH)
    val valley = 2 * ASTERISK_ARM_HALF_WIDTH
    repeat(ASTERISK_ARMS) { arm ->
        val angle = 2 * PI.toFloat() * arm / ASTERISK_ARMS
        val alongX = cos(angle)
        val alongY = sin(angle)
        for (side in listOf(-1f, 1f)) {
            val across = side * ASTERISK_ARM_HALF_WIDTH
            add(alongX * ASTERISK_RADIUS - alongY * across, alongY * ASTERISK_RADIUS + alongX * across, end)
        }
        val between = angle + PI.toFloat() / ASTERISK_ARMS
        add(valley * cos(between), valley * sin(between), CornerRounding.Unrounded)
    }
    return RoundedPolygon(vertices, perVertexRounding = rounding)
}

/** The asterisk as one closed contour around the origin in shape units. The library's first vertex points right; turn it up. */
private val asteriskPath: Path by lazy {
    Path().apply {
        val cubics = asteriskPolygon().cubics
        moveTo(cubics.first().anchor0Y, -cubics.first().anchor0X)
        cubics.forEach { cubic ->
            cubicTo(
                cubic.control0Y,
                -cubic.control0X,
                cubic.control1Y,
                -cubic.control1X,
                cubic.anchor1Y,
                -cubic.anchor1X,
            )
        }
        close()
    }
}

internal class ShapeOutline(val radii: FloatArray)

private fun PinStar.polygon(): RoundedPolygon = RoundedPolygon.star(
    points,
    STAR_OUTER_RADIUS,
    innerRadius,
    CornerRounding(rounding),
    innerRounding = CornerRounding(rounding),
)

private const val CURVE_STEPS = 16

private fun RoundedPolygon.flattened(): List<Offset> = cubics.flatMap { cubic ->
    (0 until CURVE_STEPS).map { step ->
        val t = step / CURVE_STEPS.toFloat()
        val u = 1 - t
        val x = u * u * u * cubic.anchor0X + 3 * u * u * t * cubic.control0X + 3 * u * t * t * cubic.control1X + t * t * t * cubic.anchor1X
        val y = u * u * u * cubic.anchor0Y + 3 * u * u * t * cubic.control0Y + 3 * u * t * t * cubic.control1Y + t * t * t * cubic.anchor1Y
        Offset(x, y)
    }
}

/** The distance from the origin to the outline at each sample angle, with the library's right-pointing first vertex turned up. */
private fun RoundedPolygon.radialSamples(): FloatArray {
    val points = flattened()
    val rotation = (-PI / 2).toFloat()
    return FloatArray(OUTLINE_SAMPLES) { sample ->
        val angle = 2 * PI.toFloat() * sample / OUTLINE_SAMPLES - rotation
        rayDistance(points, cos(angle), sin(angle))
    }
}

private fun PinStar.outline(): ShapeOutline {
    val radii = polygon().radialSamples()
    // Rounding shaves the tips by different amounts; scale so every star reaches the same radius.
    val scale = STAR_OUTER_RADIUS / radii.max()
    return ShapeOutline(FloatArray(OUTLINE_SAMPLES) { radii[it] * scale })
}

/** Distance from the origin to the closed polyline [points] along the ray (dx, dy). The shapes are star-shaped, so the farthest hit is the outline. */
private fun rayDistance(points: List<Offset>, dx: Float, dy: Float): Float {
    var farthest = 0f
    for (i in points.indices) {
        val a = points[i]
        val b = points[(i + 1) % points.size]
        val ex = b.x - a.x
        val ey = b.y - a.y
        val denominator = dx * ey - dy * ex
        if (denominator == 0f) continue
        val along = (a.x * ey - a.y * ex) / denominator
        val across = (a.x * dy - a.y * dx) / denominator
        if (along > farthest && across in -1e-4f..1.0001f) farthest = along
    }
    return farthest
}

internal val asteriskRadii: FloatArray by lazy { asteriskPolygon().radialSamples() }

internal val starOutlines: Map<PinStar, ShapeOutline> by lazy { PinStar.entries.associateWith { it.outline() } }

/**
 * The six PIN slots, each a fixed 40dp cell. An empty slot is an outline asterisk; a typed digit pops a
 * star out of it, and the shape melts into the same asterisk, filled. Deleting shrinks the filled
 * asterisk back into the outline, and a cleared PIN does that slot by slot. With system animations off every slot just
 * jumps to its resting look.
 */
@Composable
fun PinIndicators(
    currentPin: String,
    isError: Boolean,
    modifier: Modifier = Modifier,
) {
    // `clearAndSetSemantics` drops the drawn slots and replaces them with one spoken progress
    // string; `contentDescription` (rather than `stateDescription`) because there is no control
    // here for a state to belong to.
    val progressDescription = stringResource(
        R.string.content_desc_pin_progress,
        enteredPinDigitCount(currentPin),
        PIN_INDICATOR_COUNT,
    )
    val reducedMotion = rememberMotionReduced()
    val enteredCount = enteredPinDigitCount(currentPin)
    val stars = remember { arrayOfNulls<PinStar>(PIN_INDICATOR_COUNT) }
    assignPinStars(stars, enteredCount)
    val previous = remember {
        object {
            var count = 0
        }
    }
    val removedTogether = previous.count - enteredCount > 1
    SideEffect { previous.count = enteredCount }

    val ringColor = NyxTheme.colors.content
    val dotColor = if (isError) NyxTheme.colors.errorText else ringColor

    BoxWithConstraints(
        modifier = modifier
            .padding(vertical = RowVerticalPadding)
            .clearAndSetSemantics { contentDescription = progressDescription },
    ) {
        // The gap shrinks first when the row would not fit: at 320dp wide with the PIN screen's
        // gutters it is 0 and the six cells exactly fill the 240dp that is left.
        val gap = if (constraints.hasBoundedWidth) pinCellGap(maxWidth.value).dp else CellGap
        Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
            repeat(PIN_INDICATOR_COUNT) { index ->
                PinSlot(
                    star = stars[index],
                    filled = index < enteredCount,
                    clearDelayMillis = if (removedTogether) (index - enteredCount) * CLEAR_STAGGER_MILLIS else 0L,
                    ringColor = ringColor,
                    dotColor = dotColor,
                    reducedMotion = reducedMotion,
                )
            }
        }
    }
}

/** The gap between cells in dp for a row that may be [availableDp] wide: 12 when it fits, down to 0. */
internal fun pinCellGap(availableDp: Float): Float = ((availableDp - PIN_INDICATOR_COUNT * CELL_DP) / (PIN_INDICATOR_COUNT - 1)).coerceIn(0f, CELL_GAP_DP)

/** One slot in a [cell] square; a transparent [ringColor] leaves the empty slot clean. */
@Composable
internal fun PinSlot(
    star: PinStar?,
    filled: Boolean,
    clearDelayMillis: Long,
    ringColor: Color,
    dotColor: Color,
    reducedMotion: Boolean,
    cell: Dp = CellSize,
) {
    // Both clocks count milliseconds. `append` rests at its end when filled; `delete` rests at 0
    // while the dot is showing and at its end once the ring is back.
    val append = remember { Animatable(if (filled) SETTLE_END_MILLIS else 0f) }
    val delete = remember { Animatable(if (filled) 0f else DELETE_END_MILLIS) }
    val outline = remember(star) { star?.let { starOutlines.getValue(it) } }
    val path = remember { Path() }
    val layerPath = remember { Path() }

    LaunchedEffect(filled, reducedMotion) {
        if (filled) {
            if (append.value == SETTLE_END_MILLIS && delete.value == 0f) return@LaunchedEffect
            delete.snapTo(0f)
            append.snapTo(0f)
            if (reducedMotion) {
                append.snapTo(SETTLE_END_MILLIS)
            } else {
                append.animateTo(SETTLE_END_MILLIS, tween(SETTLE_END_MILLIS.toInt(), easing = LinearEasing))
            }
        } else {
            append.snapTo(0f)
            if (delete.value == DELETE_END_MILLIS) return@LaunchedEffect
            if (reducedMotion) {
                delete.snapTo(DELETE_END_MILLIS)
            } else {
                delay(clearDelayMillis)
                delete.animateTo(DELETE_END_MILLIS, tween(DELETE_END_MILLIS.toInt(), easing = LinearEasing))
            }
        }
    }

    Canvas(modifier = Modifier.size(cell)) {
        val unit = size.minDimension / SHAPE_UNITS
        val center = Offset(size.width / 2, size.height / 2)
        if (filled && outline != null) {
            drawAppend(outline, append.value, center, unit, dotColor, path, layerPath)
        } else {
            drawDelete(delete.value, center, unit, ringColor, dotColor)
        }
    }
}

/**
 * The outlines an append frame fills, as a radius per sample. Each is filled in the same colour, and
 * they are drawn as one union so a translucent colour is not darker where they overlap. Once the
 * animation has run its course the only thing left is the filled asterisk.
 */
internal fun appendLayers(outline: ShapeOutline, millis: Float): List<FloatArray> {
    if (millis >= SETTLE_END_MILLIS) return listOf(asteriskRadii.copyOf())
    if (millis < POP_END_MILLIS) return listOf(FloatArray(OUTLINE_SAMPLES) { outline.radii[it] * millis / POP_END_MILLIS })
    val settle = (millis - POP_END_MILLIS) / (SETTLE_END_MILLIS - POP_END_MILLIS)
    val shapeScale = 1f + (SHAPE_SETTLED_SCALE - 1f) * ShapeSettleEasing.transform(settle)
    val morph = BlobMorphEasing.transform(settle)
    return listOf(
        FloatArray(OUTLINE_SAMPLES) { outline.radii[it] * shapeScale },
        FloatArray(OUTLINE_SAMPLES) {
            val blob = outline.radii[it] * BLOB_SCALE
            blob + (asteriskRadii[it] - blob) * morph
        },
    )
}

private fun DrawScope.drawAppend(outline: ShapeOutline, millis: Float, center: Offset, unit: Float, color: Color, path: Path, layerPath: Path) {
    if (millis >= SETTLE_END_MILLIS) {
        withTransform({
            translate(center.x, center.y)
            scale(unit, unit, pivot = Offset.Zero)
        }) { drawFilledAsterisk(color) }
        return
    }
    val layers = appendLayers(outline, millis)
    traceOutline(path, center, unit, layers.first())
    for (layer in layers.drop(1)) {
        traceOutline(layerPath, center, unit, layer)
        path.op(path, layerPath, PathOperation.Union)
    }
    val settle = ((millis - POP_END_MILLIS) / (SETTLE_END_MILLIS - POP_END_MILLIS)).coerceIn(0f, 1f)
    val stroke = RING_STROKE * unit * BlobMorphEasing.transform(settle)
    inOneAlpha(color, Rect(Offset.Zero, size)) { opaque ->
        drawPath(path, opaque)
        if (stroke > 0f) {
            traceOutline(layerPath, center, unit, layers.last())
            drawPath(layerPath, opaque, style = Stroke(width = stroke, join = StrokeJoin.Round))
        }
    }
}

/** The filled asterisk with the outline's stroke added, so it is as big as the empty slot. */
private fun DrawScope.drawFilledAsterisk(color: Color) {
    inOneAlpha(color, Rect(-SHAPE_UNITS, -SHAPE_UNITS, SHAPE_UNITS, SHAPE_UNITS)) { opaque ->
        drawPath(asteriskPath, opaque)
        drawPath(asteriskPath, opaque, style = Stroke(width = RING_STROKE, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

/**
 * Draws [block] opaque into a layer that takes [color]'s alpha once, so where a fill and its stroke
 * overlap the colour does not double up into a brighter edge.
 */
private inline fun DrawScope.inOneAlpha(color: Color, bounds: Rect, block: DrawScope.(Color) -> Unit) {
    drawIntoCanvas { canvas ->
        canvas.saveLayer(bounds, Paint().apply { alpha = color.alpha })
        block(color.copy(alpha = 1f))
        canvas.restore()
    }
}

private fun DrawScope.drawDelete(millis: Float, center: Offset, unit: Float, ringColor: Color, dotColor: Color) {
    val shrink = (millis / SHRINK_END_MILLIS).coerceIn(0f, 1f)
    val fade = ((millis - SHRINK_END_MILLIS) / (DELETE_END_MILLIS - SHRINK_END_MILLIS)).coerceIn(0f, 1f)
    val ringScale = RING_SHRUNK_SCALE + (1f - RING_SHRUNK_SCALE) * fade
    withTransform({
        translate(center.x, center.y)
        scale(unit * ringScale, unit * ringScale, pivot = Offset.Zero)
    }) {
        drawPath(asteriskPath, ringColor.copy(alpha = 1f - (1f - ringColor.alpha) * (1f - ringColor.alpha)), style = Stroke(width = RING_STROKE, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
    if (fade < 1f) {
        val fillScale = 1f + (FILL_SHRUNK_SCALE - 1f) * shrink
        withTransform({
            translate(center.x, center.y)
            scale(unit * fillScale, unit * fillScale, pivot = Offset.Zero)
        }) {
            drawFilledAsterisk(dotColor.copy(alpha = dotColor.alpha * (1f - fade)))
        }
    }
}

private fun traceOutline(path: Path, center: Offset, unit: Float, radii: FloatArray) {
    path.rewind()
    for (sample in 0 until OUTLINE_SAMPLES) {
        val angle = 2 * PI.toFloat() * sample / OUTLINE_SAMPLES
        val radius = radii[sample] * unit
        val x = center.x + radius * cos(angle)
        val y = center.y + radius * sin(angle)
        if (sample == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    path.close()
}

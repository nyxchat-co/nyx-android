@file:OptIn(ExperimentalHazeApi::class)

package com.nyx.nyxchat.ui.components

import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.findNearestAncestor
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.unit.roundToIntSize
import androidx.compose.ui.unit.toSize
import dev.chrisbanes.haze.ExperimentalHazeApi
import dev.chrisbanes.haze.HazeArea
import dev.chrisbanes.haze.HazeSourceNode
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.LocalHazeStyle

/**
 * The picture of `hazeEffect` without tint and noise. Haze itself lays its noise into every blur, also at a strength of zero, and
 * that shader alone makes Metal hold about 100 MB for as long as the window draws, even if that is only a blinking caret.
 */
internal fun Modifier.backdropBlur(state: HazeState): Modifier = this then BackdropBlurElement(state)

/** Haze keeps the key of its sources to itself, but every source tells it. */
private val SourceKey = HazeSourceNode(HazeState()).traverseKey

private data class BackdropBlurElement(val state: HazeState) : ModifierNodeElement<BackdropBlurNode>() {
    override fun create() = BackdropBlurNode(state)

    override fun update(node: BackdropBlurNode) {
        node.state = state
    }
}

private class BackdropBlurNode(var state: HazeState) :
    Modifier.Node(),
    DrawModifierNode,
    GlobalPositionAwareModifierNode,
    CompositionLocalConsumerModifierNode {

    private var bounds = Rect.Zero
    private var window = Rect.Zero
    private var layer: GraphicsLayer? = null

    // While a list scrolls, Compose can place and draw a node it has detached: https://github.com/chrisbanes/haze/issues/665
    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        if (!isAttached) return
        val newBounds = coordinates.boundsOnWindow()
        val newWindow = coordinates.findRootCoordinates().boundsOnWindow()
        if (newBounds == bounds && newWindow == window) return
        bounds = newBounds
        window = newWindow
        invalidateDraw()
    }

    override fun onDetach() {
        layer?.let(requireGraphicsContext()::releaseGraphicsLayer)
        layer = null
    }

    override fun ContentDrawScope.draw() {
        if (!isAttached) return
        val areas = areasBehind()
        if (areas.isNotEmpty()) drawBlurred(areas)
        drawContent()
    }

    /** From the lowest to the highest. A node inside a source sees only what lies under that source, never itself. */
    private fun areasBehind(): List<HazeArea> {
        val around = (findNearestAncestor(SourceKey) as? HazeSourceNode)?.takeIf { it.state === state }
        return state.areas.filter { around == null || it.zIndex < around.zIndex }.sortedBy(HazeArea::zIndex)
    }

    private fun DrawScope.drawBlurred(areas: List<HazeArea>) {
        val style = currentValueOf(LocalHazeStyle)
        val radius = style.blurRadius.toPx()
        // What stands within the radius around the node shows in the blur too
        val source = bounds.inflate(radius).intersect(window)
        val pixels = source.size.takeUnless { source.isEmpty }?.roundToIntSize() ?: return
        if (pixels.width == 0 || pixels.height == 0) return
        val blurred = layer ?: requireGraphicsContext().createGraphicsLayer().also { layer = it }
        blurred.record(size = pixels) {
            drawRect(style.backgroundColor)
            areas.forEach { area ->
                val content = area.contentLayer?.takeUnless { it.isReleased || it.size.width <= 0 || it.size.height <= 0 }
                val at = area.positionOnScreen
                if (content != null && at.isSpecified) translate(at.x - source.left, at.y - source.top) { drawLayer(content) }
            }
        }
        // Without an outline of its own a layer stays clipped to the size it was first drawn with (Compose 1.10.3)
        blurred.setRectOutline(size = pixels.toSize())
        blurred.clip = true
        blurred.renderEffect = BlurEffect(radius, radius, TileMode.Clamp)
        clipRect { translate(source.left - bounds.left, source.top - bounds.top) { drawLayer(blurred) } }
    }
}

private fun LayoutCoordinates.boundsOnWindow() = Rect(positionInWindow(), size.toSize())

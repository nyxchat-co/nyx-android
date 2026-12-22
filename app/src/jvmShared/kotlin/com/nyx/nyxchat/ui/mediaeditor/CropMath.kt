package com.nyx.nyxchat.ui.mediaeditor

import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** A rectangle in the picture's own pixels, edges as fractions of a pixel while it is dragged. */
internal data class CropRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
}

internal enum class CropCorner { TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT }

/** Where a picture sits in the space the editor gives it: scaled by [scale], its top left at ([offsetX], [offsetY]). */
internal data class ImageFit(val scale: Float, val offsetX: Float, val offsetY: Float)

/** The crop tool's maths (`docs/protocols/attachments.md`), apart from the screen so a table can test them. */
internal object CropMath {

    /** The whole picture. */
    fun full(width: Int, height: Int): CropRect = CropRect(0f, 0f, width.toFloat(), height.toFloat())

    /** [width] × [height] shown as large as fits in [boxWidth] × [boxHeight], centred. */
    fun fit(width: Int, height: Int, boxWidth: Float, boxHeight: Float): ImageFit {
        val scale = min(boxWidth / width, boxHeight / height)
        return ImageFit(scale, (boxWidth - width * scale) / 2f, (boxHeight - height * scale) / 2f)
    }

    /**
     * [rect] with [corner] moved by ([dx], [dy]) picture pixels. The corner stays inside the
     * [imageWidth] × [imageHeight] picture and at least [minSide] from the edges opposite it, so
     * the rectangle never turns inside out or shrinks to nothing.
     */
    fun drag(rect: CropRect, corner: CropCorner, dx: Float, dy: Float, imageWidth: Int, imageHeight: Int, minSide: Float): CropRect {
        val movesLeft = corner == CropCorner.TOP_LEFT || corner == CropCorner.BOTTOM_LEFT
        val movesTop = corner == CropCorner.TOP_LEFT || corner == CropCorner.TOP_RIGHT
        val side = min(minSide, min(imageWidth, imageHeight).toFloat())
        return CropRect(
            left = if (movesLeft) (rect.left + dx).coerceIn(0f, rect.right - side) else rect.left,
            top = if (movesTop) (rect.top + dy).coerceIn(0f, rect.bottom - side) else rect.top,
            right = if (movesLeft) rect.right else (rect.right + dx).coerceIn(rect.left + side, imageWidth.toFloat()),
            bottom = if (movesTop) rect.bottom else (rect.bottom + dy).coerceIn(rect.top + side, imageHeight.toFloat()),
        )
    }

    /** [rect] after its picture, [imageHeight] px tall, is turned a quarter clockwise. */
    fun rotateClockwise(rect: CropRect, imageHeight: Int): CropRect = CropRect(left = imageHeight - rect.bottom, top = rect.left, right = imageHeight - rect.top, bottom = rect.right)

    /** The corner of [rect] within [reach] of ([x], [y]), the nearest when two are; null when none is. */
    fun cornerAt(rect: CropRect, x: Float, y: Float, reach: Float): CropCorner? {
        val corners = mapOf(
            CropCorner.TOP_LEFT to (rect.left to rect.top),
            CropCorner.TOP_RIGHT to (rect.right to rect.top),
            CropCorner.BOTTOM_LEFT to (rect.left to rect.bottom),
            CropCorner.BOTTOM_RIGHT to (rect.right to rect.bottom),
        )
        return corners.minByOrNull { (_, point) -> hypot(point.first - x, point.second - y) }
            ?.takeIf { (_, point) -> hypot(point.first - x, point.second - y) <= reach }
            ?.key
    }

    /** [rect] as whole pixels (x, y, width, height) inside the picture, at least one pixel each way. */
    fun toPixels(rect: CropRect, imageWidth: Int, imageHeight: Int): IntArray {
        val left = rect.left.roundToInt().coerceIn(0, imageWidth - 1)
        val top = rect.top.roundToInt().coerceIn(0, imageHeight - 1)
        val right = max(left + 1, rect.right.roundToInt()).coerceAtMost(imageWidth)
        val bottom = max(top + 1, rect.bottom.roundToInt()).coerceAtMost(imageHeight)
        return intArrayOf(left, top, right - left, bottom - top)
    }
}

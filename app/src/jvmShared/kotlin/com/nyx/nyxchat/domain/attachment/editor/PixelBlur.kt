package com.nyx.nyxchat.domain.attachment.editor

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max

/**
 * The blur brush of the media editor (`docs/protocols/attachments.md`): it pixelates, in place, so a blurred
 * region keeps no detail that could be sharpened again. Each cell of a grid the whole picture
 * shares becomes the average of its pixels, and every pixel of a cell the brush covers takes that
 * average.
 *
 * Pure: it works on an ARGB array, so the maths stand apart from `Bitmap`.
 */
internal object PixelBlur {

    /**
     * The grid's cell size for a picture [width] × [height] and a brush of [radius] px: the brush's
     * radius or 1/24 of the long edge, whichever is larger, and at least 12 px. A brush therefore
     * never covers more than a few cells, and a face or a line of text falls into a handful of them.
     * The same rule holds on iOS.
     */
    fun blockFor(width: Int, height: Int, radius: Int): Int = maxOf(MIN_BLOCK, radius, max(width, height) / BLOCKS_PER_EDGE)

    /**
     * Pixelates the disc of [radius] around ([centerX], [centerY]) in [pixels], which hold the
     * region of [regionWidth] × [regionHeight] whose top left corner is ([regionX], [regionY]) in the
     * picture. Cells follow the picture's grid, not the region's, so the region should start on a
     * cell edge; a cell cut by the region's edge averages what the region holds of it.
     */
    fun pixelate(
        pixels: IntArray,
        regionX: Int,
        regionY: Int,
        regionWidth: Int,
        regionHeight: Int,
        centerX: Int,
        centerY: Int,
        radius: Int,
        block: Int,
    ) {
        val firstCellX = floor((centerX - radius).toDouble() / block).toInt() * block
        val firstCellY = floor((centerY - radius).toDouble() / block).toInt() * block
        val endX = ceil((centerX + radius + 1).toDouble() / block).toInt() * block
        val endY = ceil((centerY + radius + 1).toDouble() / block).toInt() * block
        val reach = radius.toLong() * radius
        var cellY = firstCellY
        while (cellY < endY) {
            var cellX = firstCellX
            while (cellX < endX) {
                pixelateCell(pixels, regionX, regionY, regionWidth, regionHeight, cellX, cellY, block, centerX, centerY, reach)
                cellX += block
            }
            cellY += block
        }
    }

    private fun pixelateCell(
        pixels: IntArray,
        regionX: Int,
        regionY: Int,
        regionWidth: Int,
        regionHeight: Int,
        cellX: Int,
        cellY: Int,
        block: Int,
        centerX: Int,
        centerY: Int,
        reach: Long,
    ) {
        val left = max(cellX, regionX)
        val top = max(cellY, regionY)
        val right = minOf(cellX + block, regionX + regionWidth)
        val bottom = minOf(cellY + block, regionY + regionHeight)
        if (left >= right || top >= bottom) return

        var alpha = 0L
        var red = 0L
        var green = 0L
        var blue = 0L
        for (y in top until bottom) {
            val row = (y - regionY) * regionWidth - regionX
            for (x in left until right) {
                val argb = pixels[row + x]
                alpha += argb ushr 24
                red += (argb shr 16) and 0xFF
                green += (argb shr 8) and 0xFF
                blue += argb and 0xFF
            }
        }
        val count = (right - left).toLong() * (bottom - top)
        val average = ((alpha / count).toInt() shl 24) or ((red / count).toInt() shl 16) or ((green / count).toInt() shl 8) or (blue / count).toInt()

        for (y in top until bottom) {
            val row = (y - regionY) * regionWidth - regionX
            val dy = (y - centerY).toLong()
            for (x in left until right) {
                val dx = (x - centerX).toLong()
                if (dx * dx + dy * dy <= reach) pixels[row + x] = average
            }
        }
    }

    private const val MIN_BLOCK = 12
    private const val BLOCKS_PER_EDGE = 24
}

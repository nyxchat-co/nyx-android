package com.nyx.nyxchat.domain.attachment.editor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import androidx.core.graphics.createBitmap
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.IOException
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * What the media editor does to its working copy of a photo (`docs/protocols/attachments.md`). Every edit
 * lands in the pixels: a stroke is painted into them and the blur brush pixelates them
 * ([PixelBlur]), so nothing the editor shows is a layer over the picture.
 *
 * Crop and rotate return a new mutable bitmap and leave their input as it was, which is what the
 * editor's in-memory undo keeps; stroke and blur change the bitmap they are given.
 */
internal object PhotoEdits {

    /** [source] turned a quarter clockwise. */
    fun rotateClockwise(source: Bitmap): Bitmap {
        val matrix = Matrix().apply {
            setRotate(90f)
            postTranslate(source.height.toFloat(), 0f)
        }
        val turned = createBitmap(source.height, source.width)
        Canvas(turned).drawBitmap(source, matrix, null)
        return turned
    }

    /** The EXIF orientation [bytes] carry, or normal when there is none or it cannot be read. */
    fun exifOrientation(bytes: ByteArray): Int = try {
        ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    } catch (e: IOException) {
        ExifInterface.ORIENTATION_NORMAL
    } catch (e: RuntimeException) {
        ExifInterface.ORIENTATION_NORMAL
    }

    /**
     * [source] turned and mirrored as its EXIF [orientation] says it is shown. `BitmapFactory`, the
     * decoder of API 26 and 27, applies none; `ImageDecoder` (API 28+) already has.
     */
    fun oriented(source: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.apply {
                setRotate(180f)
                postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSPOSE -> matrix.apply {
                setRotate(90f)
                postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> matrix.apply {
                setRotate(-90f)
                postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(-90f)
            else -> return source
        }
        val bounds = android.graphics.RectF(0f, 0f, source.width.toFloat(), source.height.toFloat()).also(matrix::mapRect)
        matrix.postTranslate(-bounds.left, -bounds.top)
        val shown = createBitmap(bounds.width().roundToInt(), bounds.height().roundToInt())
        Canvas(shown).drawBitmap(source, matrix, null)
        source.recycle()
        return shown
    }

    /** The [width] × [height] part of [source] whose top left corner is ([x], [y]). */
    fun crop(source: Bitmap, x: Int, y: Int, width: Int, height: Int): Bitmap {
        val cropped = createBitmap(width, height)
        Canvas(cropped).drawBitmap(source, Matrix().apply { setTranslate(-x.toFloat(), -y.toFloat()) }, null)
        return cropped
    }

    /** A line of [diameter] px from ([fromX], [fromY]) to ([toX], [toY]) in [argb], round at both ends. */
    fun stroke(bitmap: Bitmap, fromX: Float, fromY: Float, toX: Float, toY: Float, diameter: Float, argb: Int) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = argb
            strokeWidth = diameter
            strokeCap = Paint.Cap.ROUND
            style = Paint.Style.STROKE
        }
        Canvas(bitmap).drawLine(fromX, fromY, toX, toY, paint)
    }

    /** Pixelates the brush's disc of [diameter] px at ([x], [y]) and, from the last point, every step between. */
    fun blur(bitmap: Bitmap, fromX: Float, fromY: Float, toX: Float, toY: Float, diameter: Float) {
        val radius = max(1, (diameter / 2f).toInt())
        val block = PixelBlur.blockFor(bitmap.width, bitmap.height, radius)
        val step = max(1f, radius / 2f)
        val steps = max(1, ceil(hypot(toX - fromX, toY - fromY) / step).toInt())
        for (i in 1..steps) {
            val t = i / steps.toFloat()
            blurDisc(bitmap, (fromX + (toX - fromX) * t).toInt(), (fromY + (toY - fromY) * t).toInt(), radius, block)
        }
    }

    private fun blurDisc(bitmap: Bitmap, centerX: Int, centerY: Int, radius: Int, block: Int) {
        val left = max(0, floor((centerX - radius).toDouble() / block).toInt() * block)
        val top = max(0, floor((centerY - radius).toDouble() / block).toInt() * block)
        val right = min(bitmap.width, ceil((centerX + radius + 1).toDouble() / block).toInt() * block)
        val bottom = min(bitmap.height, ceil((centerY + radius + 1).toDouble() / block).toInt() * block)
        if (left >= right || top >= bottom) return
        val width = right - left
        val height = bottom - top
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, left, top, width, height)
        PixelBlur.pixelate(pixels, left, top, width, height, centerX, centerY, radius, block)
        bitmap.setPixels(pixels, 0, width, left, top, width, height)
        pixels.fill(0)
    }

    /** A copy of [bitmap] that edits can change, which an undo step keeps as it was. */
    fun copyOf(bitmap: Bitmap): Bitmap = bitmap.copy(Bitmap.Config.ARGB_8888, true)
}

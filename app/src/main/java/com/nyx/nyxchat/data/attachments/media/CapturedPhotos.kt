package com.nyx.nyxchat.data.attachments.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import androidx.core.graphics.createBitmap
import java.io.ByteArrayOutputStream
import java.io.IOException

/**
 * Turns a frame the in-app camera delivered upright, in memory (`docs/protocols/attachments.md`, "On the device", "Camera
 * photos": the frame stays in memory and is re-encoded straight into the cipher; no file is
 * written).
 *
 * CameraX hands an in-memory capture over as the sensor wrote it, with the clockwise turn that
 * makes it upright beside it (`ImageInfo.rotationDegrees`). The pixels are decoded with
 * `BitmapFactory`, which applies no EXIF orientation, so the turn is applied exactly once, by one
 * `Matrix`; the result is written as a JPEG with no metadata at all, the platform encoder's ICC
 * profile left out as the preparer leaves it out ([IccProfileDroppingStream]), so the kept frame
 * passes [ContainerMetadataGuard] as the preparer's output does. The preparer then re-encodes it
 * like any picked photo ([ImageReencoder]: the long edge, the guard, the thumbnail).
 *
 * The decode samples the frame down first, to the long edge of the media quality chosen when it is
 * kept ([PhotoSizing.photo]): a power-of-two sample that stays at or above that edge, so a
 * frame of 20 to 40 MP never costs its full pixel memory here, nor a second copy of it for the
 * turn, and the preparer still has the pixels its level keeps. The input array is zeroed once
 * decoded, however this ends. Nothing here logs.
 */
internal object CapturedPhotos {

    /** The quality the upright frame is written at: the preparer's pass is the lossy one that counts. */
    private const val JPEG_QUALITY = 95

    /**
     * [jpeg] turned by [rotationDegrees] clockwise, as a JPEG with no metadata; null when it cannot
     * be decoded or written. It is decoded at the smallest power-of-two sample that keeps its long
     * edge at or above [maxLongEdge], whatever its size.
     */
    fun upright(jpeg: ByteArray, rotationDegrees: Int, maxLongEdge: Int): ByteArray? {
        try {
            val bitmap = decode(jpeg, rotationDegrees, maxLongEdge) ?: return null
            try {
                return encode(bitmap, initialCapacity = jpeg.size)
            } finally {
                bitmap.recycle()
            }
        } catch (e: IOException) {
            return null
        } catch (e: RuntimeException) {
            return null
        } catch (e: OutOfMemoryError) {
            return null
        } finally {
            jpeg.fill(0)
        }
    }

    /**
     * [bitmap] as a JPEG with no metadata, over white where it is transparent; null when it cannot
     * be written. The media editor's export is this too, so an edited photo is as clean as a frame.
     */
    fun encode(bitmap: Bitmap, initialCapacity: Int = 1 shl 16): ByteArray? {
        val flat = if (bitmap.hasAlpha()) onWhite(bitmap) else bitmap
        try {
            val out = ByteArrayOutputStream(initialCapacity)
            val dropping = IccProfileDroppingStream(out)
            if (!flat.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, dropping)) return null
            dropping.finish()
            return out.toByteArray()
        } finally {
            if (flat !== bitmap) flat.recycle()
        }
    }

    private fun onWhite(bitmap: Bitmap): Bitmap {
        val flat = createBitmap(bitmap.width, bitmap.height)
        flat.eraseColor(Color.WHITE)
        Canvas(flat).drawBitmap(bitmap, 0f, 0f, null)
        return flat
    }

    private fun decode(jpeg: ByteArray, rotationDegrees: Int, maxLongEdge: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val (targetWidth, targetHeight) = PhotoSizing.fitLongEdge(bounds.outWidth, bounds.outHeight, maxLongEdge)
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, targetWidth, targetHeight)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, options) ?: return null
        val turn = ((rotationDegrees % 360) + 360) % 360
        if (turn == 0) return decoded

        val matrix = Matrix().apply { setRotate(turn.toFloat()) }
        val turned = try {
            Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
        } catch (e: Throwable) {
            decoded.recycle()
            throw e
        }
        if (turned !== decoded) decoded.recycle()
        return turned
    }

    /** The largest power of two that keeps a sampled [width] × [height] at least [targetWidth] × [targetHeight]. */
    private fun sampleSize(width: Int, height: Int, targetWidth: Int, targetHeight: Int): Int {
        var sample = 1
        while (width / (sample * 2) >= targetWidth && height / (sample * 2) >= targetHeight) sample *= 2
        return sample
    }
}

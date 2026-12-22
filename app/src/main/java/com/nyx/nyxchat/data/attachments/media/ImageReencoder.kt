package com.nyx.nyxchat.data.attachments.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Rect
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.exifinterface.media.ExifInterface
import com.nyx.nyxchat.data.attachments.crypto.SniffedType
import com.nyx.nyxchat.domain.attachment.model.MediaQuality
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import javax.inject.Inject

/** Writes [bitmap] as [format] at [quality] into [output]: `Bitmap.compress`, outside tests. */
fun interface BitmapEncoder {
    fun encode(bitmap: Bitmap, format: Bitmap.CompressFormat, quality: Int, output: OutputStream): Boolean
}

/**
 * Re-encodes a photo the user picked from their own device (`docs/protocols/attachments.md`, "On the device", image row), so
 * that none of the original's metadata leaves it: EXIF with GPS, XMP, MakerNotes, comments and the
 * embedded EXIF thumbnail all stay behind, because only decoded pixels are written again. Every
 * still format the platform decodes is re-encoded, whatever the picker redacted.
 *
 * 1. The first [MediaSniffer.HEAD_SIZE] bytes are sniffed: anything but a JPEG, PNG, GIF, WebP,
 *    HEIF or AVIF is [ReencodeRefusal.NOT_AN_IMAGE] at once, and nothing more of it is read.
 * 2. The source is read into memory, at most [maxSourceBytes]. It is the user's own file and is
 *    decoded in this process; the array is zeroed once decoded.
 *    An animated GIF, WebP or PNG is [ReencodeRefusal.ANIMATED] before any decoder sees it
 *    ([AnimatedImages]), on every API level.
 * 3. The header is read before any pixel memory exists: API 28+ in `ImageDecoder`'s
 *    `OnHeaderDecodedListener`, which also reports animation (HEIF and AVIF sequences included),
 *    below that with `BitmapFactory`'s `inJustDecodeBounds`. More than [PhotoSizing.MAX_SOURCE_PIXELS] is
 *    refused there. HEIF decodes from API 28 and AVIF from API 31; below that they are
 *    [ReencodeRefusal.UNDECODABLE].
 * 4. The decode brings the picture to its [ImageGeometry], with the orientation applied and the
 *    colours in sRGB: [ImageGeometry.Chat] brings the long edge to at most [PhotoSizing.MAX_LONG_EDGE], or to
 *    the [MediaQuality.HD] level's longer one ([PhotoSizing.photo]);
 *    [ImageGeometry.Whistle] scales it, up or down, to exactly [PhotoSizing.WHISTLE_LONG_EDGE] and centre-crops
 *    the short edge down to a multiple of [PhotoSizing.WHISTLE_SHORT_EDGE_STEP] ([PhotoSizing.boxOf]). API 28+ decodes
 *    through `ImageDecoder`, which applies the EXIF orientation itself, `setTargetSize`, `setCrop`
 *    and the software allocator; API 26 and 27 through `BitmapFactory` with an `inSampleSize`, then
 *    one `Matrix` that scales to the exact size and applies the orientation `ExifInterface` reads,
 *    then the crop. Only those steps have two bitmaps alive at once, the one before and the one
 *    after, and the one before is recycled at once.
 * 5. On API 34+ the gain map an Ultra HDR JPEG decodes with is dropped ([dropGainmap]).
 * 6. The bitmap is written into memory by `Bitmap.compress`: PNG when it has alpha, JPEG at quality
 *    [PhotoSizing.JPEG_QUALITY] (the [MediaQuality.HD] level's higher one) otherwise, without the ICC profile
 *    the platform's JPEG encoder adds ([IccProfileDroppingStream]). More than [maxOutputBytes] is
 *    refused. The output never touches the disk ([CappedBuffer]); what is refused is zeroed.
 *
 * A decode or encode failure, out of memory included, is a refusal, never a crash. What the source
 * stream throws (the session check, a provider failure) reaches the caller. The caller checks the
 * output with [ContainerMetadataGuard] and closes the outcome once it is encrypted. Nothing here
 * logs.
 *
 * [sdkInt] picks the decode path; it is the device's own outside tests, which use it to run the
 * API 26 path on a newer runtime. [encoder] is `Bitmap.compress` outside tests.
 */
class ImageReencoder internal constructor(
    private val sdkInt: Int,
    private val encoder: BitmapEncoder,
    private val maxSourceBytes: Int,
    private val maxOutputBytes: Int,
) : ImageCodec {
    @Inject
    constructor() : this(Build.VERSION.SDK_INT, PLATFORM_ENCODER, PhotoSizing.MAX_SOURCE_BYTES, PhotoSizing.MAX_OUTPUT_BYTES)

    /**
     * Re-encodes [source], whose provider says it is [sizeHint] bytes long (or nothing), to
     * [geometry], at [quality]: the level changes the long edge and the JPEG quality of
     * [ImageGeometry.Chat] only, [ImageGeometry.Whistle] takes the same whatever it is. Reads
     * [source] to its end unless it is refused first; the caller closes it.
     */
    override fun reencode(
        source: InputStream,
        sizeHint: Long?,
        geometry: ImageGeometry,
        quality: MediaQuality,
    ): ReencodeOutcome {
        val encoding = PhotoSizing.photo(if (geometry == ImageGeometry.Whistle) MediaQuality.STANDARD else quality)
        val read = when (val result = readPickedImage(source, sizeHint, maxSourceBytes)) {
            is SourceRead.Refused -> return ReencodeOutcome.Refused(result.reason)
            is SourceRead.Bytes -> result
        }

        val bitmap = try {
            if (AnimatedImages.isAnimated(read.bytes, read.length, read.format)) return ReencodeOutcome.Refused(ReencodeRefusal.ANIMATED)
            if (sdkInt >= Build.VERSION_CODES.P && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                decodeWithImageDecoder(read, geometry, encoding)
            } else {
                decodeWithBitmapFactory(read, geometry, encoding)
            }
        } catch (refusal: Refusal) {
            return ReencodeOutcome.Refused(refusal.reason)
        } catch (e: IOException) {
            return ReencodeOutcome.Refused(ReencodeRefusal.UNDECODABLE)
        } catch (e: RuntimeException) {
            return ReencodeOutcome.Refused(ReencodeRefusal.UNDECODABLE)
        } catch (e: OutOfMemoryError) {
            return ReencodeOutcome.Refused(ReencodeRefusal.UNDECODABLE)
        } finally {
            read.bytes.fill(0)
        }

        val written = try {
            bitmap.dropGainmap()
            write(bitmap, encoding)
        } catch (e: Throwable) {
            bitmap.recycle()
            throw e
        }
        return when (written) {
            is WriteResult.Written -> ReencodeOutcome.Reencoded(written.mediaType, bitmap.width, bitmap.height, BitmapRaster(bitmap), written.encoded)
            is WriteResult.Refused -> {
                bitmap.recycle()
                ReencodeOutcome.Refused(written.reason)
            }
        }
    }

    // decoding

    /** Thrown from a header check to stop a decode before it allocates. */
    private class Refusal(val reason: ReencodeRefusal) : RuntimeException(null, null, false, false)

    @RequiresApi(Build.VERSION_CODES.P)
    private fun decodeWithImageDecoder(read: SourceRead.Bytes, geometry: ImageGeometry, encoding: PhotoSizing.Photo): Bitmap {
        val source = ImageDecoder.createSource(ByteBuffer.wrap(read.bytes, 0, read.length))
        // The decoder applies the EXIF orientation, and reports the size as shown
        return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            PhotoSizing.refusalOf(info.size.width, info.size.height, info.mimeType, read.format, info.isAnimated)?.let { throw Refusal(it) }
            val box = PhotoSizing.boxOf(info.size.width, info.size.height, geometry, encoding.maxLongEdge) ?: throw Refusal(ReencodeRefusal.TOO_NARROW)
            if (box.scaledWidth != info.size.width || box.scaledHeight != info.size.height) decoder.setTargetSize(box.scaledWidth, box.scaledHeight)
            if (box.isCropped) decoder.crop = Rect(box.cropLeft, box.cropTop, box.cropLeft + box.width, box.cropTop + box.height)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
        }
    }

    private fun decodeWithBitmapFactory(read: SourceRead.Bytes, geometry: ImageGeometry, encoding: PhotoSizing.Photo): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(read.bytes, 0, read.length, bounds)
        PhotoSizing.refusalOf(bounds.outWidth, bounds.outHeight, bounds.outMimeType, read.format, animated = false)?.let { throw Refusal(it) }

        // The size as shown, then the same box in the stored orientation
        val orientation = orientationOf(read)
        val transposed = orientation in TRANSPOSING_ORIENTATIONS
        val box = PhotoSizing.boxOf(
            if (transposed) bounds.outHeight else bounds.outWidth,
            if (transposed) bounds.outWidth else bounds.outHeight,
            geometry,
            encoding.maxLongEdge,
        ) ?: throw Refusal(ReencodeRefusal.TOO_NARROW)
        val scaled = scaleAndTurn(read, bounds, orientation, box.scaledWidth, box.scaledHeight, transposed)
        if (!box.isCropped) return scaled

        // The crop, from the picture as shown
        val cropped = try {
            Bitmap.createBitmap(scaled, box.cropLeft, box.cropTop, box.width, box.height)
        } catch (e: Throwable) {
            scaled.recycle()
            throw e
        }
        if (cropped !== scaled) scaled.recycle()
        return cropped
    }

    /**
     * [read] decoded with an `inSampleSize` and brought by one `Matrix` to [shownWidth] ×
     * [shownHeight] as shown, turned by [orientation].
     */
    private fun scaleAndTurn(read: SourceRead.Bytes, bounds: BitmapFactory.Options, orientation: Int, shownWidth: Int, shownHeight: Int, transposed: Boolean): Bitmap {
        val storedWidth = if (transposed) shownHeight else shownWidth
        val storedHeight = if (transposed) shownWidth else shownHeight

        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, storedWidth, storedHeight)
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
            inScaled = false
        }
        val sampled = BitmapFactory.decodeByteArray(read.bytes, 0, read.length, options) ?: throw Refusal(ReencodeRefusal.UNDECODABLE)
        val matrix = orientationMatrix(orientation)
        if (matrix.isIdentity && sampled.width == storedWidth && sampled.height == storedHeight) return sampled

        // One transform: scale to the exact size in the stored orientation, then turn it
        matrix.preScale(storedWidth / sampled.width.toFloat(), storedHeight / sampled.height.toFloat())
        val shown = try {
            Bitmap.createBitmap(sampled, 0, 0, sampled.width, sampled.height, matrix, true)
        } catch (e: Throwable) {
            sampled.recycle()
            throw e
        }
        if (shown !== sampled) sampled.recycle()
        return shown
    }

    /** The EXIF orientation of the source, or normal when it has none or it cannot be read. */
    private fun orientationOf(read: SourceRead.Bytes): Int = try {
        ExifInterface(ByteArrayInputStream(read.bytes, 0, read.length)).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    } catch (e: IOException) {
        ExifInterface.ORIENTATION_NORMAL
    } catch (e: RuntimeException) {
        ExifInterface.ORIENTATION_NORMAL
    }

    /** What turns a stored picture of [orientation] the way it is shown; identity for normal and unknown values. */
    private fun orientationMatrix(orientation: Int): Matrix = Matrix().apply {
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> {
                setRotate(180f)
                postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                setRotate(90f)
                postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                setRotate(-90f)
                postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> setRotate(-90f)
        }
    }

    // writing

    private sealed interface WriteResult {
        class Written(val mediaType: String, val encoded: EncodedImage) : WriteResult

        class Refused(val reason: ReencodeRefusal) : WriteResult
    }

    /** Writes [bitmap] into memory: PNG when it has alpha, JPEG at [encoding]'s quality otherwise. */
    private fun write(bitmap: Bitmap, encoding: PhotoSizing.Photo): WriteResult {
        val png = bitmap.hasAlpha()
        val buffer = CappedBuffer(maxOutputBytes)
        val written = try {
            if (png) {
                encoder.encode(bitmap, Bitmap.CompressFormat.PNG, PNG_QUALITY, buffer)
            } else {
                val dropping = IccProfileDroppingStream(buffer)
                encoder.encode(bitmap, Bitmap.CompressFormat.JPEG, encoding.jpegQuality, dropping).also { if (it) dropping.finish() }
            }
        } catch (e: IOException) {
            false
        } catch (e: RuntimeException) {
            false
        } catch (e: OutOfMemoryError) {
            false
        } catch (e: Throwable) {
            buffer.zero()
            throw e
        }
        return when {
            buffer.exceeded -> WriteResult.Refused(ReencodeRefusal.OUTPUT_TOO_LARGE).also { buffer.zero() }
            !written -> WriteResult.Refused(ReencodeRefusal.ENCODE_FAILED).also { buffer.zero() }
            else -> WriteResult.Written(if (png) SniffedType.PNG.mediaType else SniffedType.JPEG.mediaType, buffer.detach())
        }
    }

    companion object {
        /** PNG is lossless: the quality is ignored. */
        private const val PNG_QUALITY = 100

        /** Orientations 5 to 8 swap the width and the height. */
        private val TRANSPOSING_ORIENTATIONS = setOf(
            ExifInterface.ORIENTATION_TRANSPOSE,
            ExifInterface.ORIENTATION_ROTATE_90,
            ExifInterface.ORIENTATION_TRANSVERSE,
            ExifInterface.ORIENTATION_ROTATE_270,
        )

        /** The largest power of two that keeps a sampled [width] × [height] at least [targetWidth] × [targetHeight]. */
        private fun sampleSize(width: Int, height: Int, targetWidth: Int, targetHeight: Int): Int {
            var sample = 1
            while (width / (sample * 2) >= targetWidth && height / (sample * 2) >= targetHeight) sample *= 2
            return sample
        }

        internal val PLATFORM_ENCODER = BitmapEncoder { bitmap, format, quality, output -> bitmap.compress(format, quality, output) }
    }
}

/**
 * Drops the gain map of a bitmap decoded from an Ultra HDR JPEG on API 34+, or carried onto a copy
 * of one by a matrix transform. `Bitmap.compress` writes a bitmap with a gain map as a JPEG/R: an
 * `hdrgm` XMP APP1, an MPF APP2 and the gain map's own JPEG after EOI, which [ContainerMetadataGuard]
 * rejects. `setGainmap` does not need a mutable bitmap. Below API 34 no bitmap has one.
 */
internal fun Bitmap.dropGainmap() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && hasGainmap()) gainmap = null
}

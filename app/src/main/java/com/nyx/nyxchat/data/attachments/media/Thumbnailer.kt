package com.nyx.nyxchat.data.attachments.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.core.graphics.scale
import com.nyx.nyxchat.data.attachments.crypto.MediaSniffer
import java.io.ByteArrayOutputStream
import java.io.IOException
import javax.inject.Inject

/**
 * The thumbnail of a re-encoded photo, for its descriptor's `thumb` (`docs/protocols/attachments.md`, "Descriptor: `navia-media/1.0/attachment`"
 * step 2): the picture scaled to at most [ThumbnailSpec.MAX_SIDE] px on its long edge, never up, and written as
 * a JPEG at a quality stepped down ([ThumbnailSpec.QUALITIES]) until it is at most [ThumbnailSpec.MAX_BYTES] bytes. A link preview's
 * thumbnail ([forLinkPreview]) is the same at 256 px and 32 768 bytes. One that fits
 * at no step is no thumbnail; receivers then show a placeholder.
 *
 * Every attempt is checked by [ContainerMetadataGuard], as the photo itself is, and must be the
 * baseline JPEG within 128 px that the descriptor's rule names; the platform encoder's ICC profile
 * is left out ([IccProfileDroppingStream]), which also leaves its bytes to the picture.
 *
 * The bitmap it is given stays the caller's, and carries no gain map ([ImageReencoder]'s output
 * never does); the scaled copy is recycled here, and the gain map a scaled copy takes over from its
 * source on API 34+ is dropped ([dropGainmap]), or the encoder would write a JPEG/R. [encoder] is
 * `Bitmap.compress` outside tests. Nothing here logs.
 */
class Thumbnailer internal constructor(
    private val encoder: BitmapEncoder,
    private val maxSide: Int = ThumbnailSpec.MAX_SIDE,
    private val maxBytes: Int = ThumbnailSpec.MAX_BYTES,
) : ThumbnailMaker {
    @Inject
    constructor() : this(ImageReencoder.PLATFORM_ENCODER)

    override fun thumbnail(image: Raster): ThumbnailOutcome = thumbnail(image.toBitmap())

    override fun decodeFrame(bytes: ByteArray, maxEdge: Int): OwnedRaster? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxEdge) sample *= 2
        val decoded: Bitmap? = try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
        } catch (e: OutOfMemoryError) {
            null
        }
        return decoded?.let(::BitmapRaster)
    }

    fun thumbnail(image: Bitmap): ThumbnailOutcome {
        val (width, height) = PhotoSizing.fitLongEdge(image.width, image.height, maxSide)
        val scaled = try {
            if (width == image.width && height == image.height) image else image.scale(width, height, filter = true).also { it.dropGainmap() }
        } catch (e: RuntimeException) {
            return ThumbnailOutcome.None
        } catch (e: OutOfMemoryError) {
            return ThumbnailOutcome.None
        }
        try {
            for (quality in ThumbnailSpec.QUALITIES) {
                val jpeg = encode(scaled, quality) ?: return ThumbnailOutcome.None
                val check = ContainerMetadataGuard.checkImage(jpeg)
                if (check is GuardResult.Rejected) return ThumbnailOutcome.Rejected(check.found)
                if (jpeg.size > maxBytes) continue
                val frame = MediaSniffer.jpegFrame(jpeg) ?: return ThumbnailOutcome.None
                if (!frame.baseline || frame.width !in 1..maxSide || frame.height !in 1..maxSide) return ThumbnailOutcome.None
                return ThumbnailOutcome.Made(jpeg)
            }
            return ThumbnailOutcome.None
        } finally {
            if (scaled !== image) scaled.recycle()
        }
    }

    /** [bitmap] as a JPEG at [quality], without the ICC profile; null when the encoder fails. */
    private fun encode(bitmap: Bitmap, quality: Int): ByteArray? {
        val output = ByteArrayOutputStream(maxBytes * 2)
        val dropping = IccProfileDroppingStream(output)
        return try {
            if (!encoder.encode(bitmap, Bitmap.CompressFormat.JPEG, quality, dropping)) return null
            dropping.finish()
            output.toByteArray()
        } catch (e: IOException) {
            null
        } catch (e: RuntimeException) {
            null
        } catch (e: OutOfMemoryError) {
            null
        }
    }

    companion object {
        /** A thumbnailer for a link preview's picture: 256 px and 32 768 bytes, the same quality ladder. */
        fun forLinkPreview(): Thumbnailer = Thumbnailer(ImageReencoder.PLATFORM_ENCODER, ThumbnailSpec.LINK_PREVIEW_MAX_SIDE, ThumbnailSpec.LINK_PREVIEW_MAX_BYTES)
    }
}

package com.nyx.nyxchat.data.attachments.media

import com.nyx.nyxchat.data.attachments.crypto.MediaSniffer
import com.nyx.nyxchat.data.attachments.crypto.SniffedType
import com.nyx.nyxchat.domain.attachment.model.MediaQuality
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Codec
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorSpace
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Data
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import javax.inject.Inject

/** A picture Skia holds; closing it frees the pixels. */
class SkiaRaster(val image: Image) : OwnedRaster {
    override val width: Int get() = image.width
    override val height: Int get() = image.height

    override fun close() = image.close()
}

/**
 * The desktop [ImageCodec] and [ThumbnailMaker] over Skia, doing what `ImageReencoder` and `Thumbnailer` do on a phone:
 * the source is sniffed and read by the same rules ([readPickedImage]), the header is checked before any pixel
 * memory exists, and the picture is drawn once, with its EXIF orientation applied and its colours in sRGB, to the
 * size and crop of [ImageGeometry] ([PhotoSizing.boxOf]). Only those pixels are encoded, PNG when the source has
 * alpha and JPEG at the quality of [MediaQuality] otherwise, from a surface with no colour space, so no EXIF, XMP,
 * MakerNote, comment, embedded thumbnail or ICC profile reaches the output. The output stays in memory
 * ([CappedBuffer]). Every failure is a refusal; what the source stream throws reaches the caller. Nothing here logs.
 */
class SkiaImageCodec internal constructor(
    private val maxSourceBytes: Int,
    private val maxOutputBytes: Int,
    private val thumbnailSide: Int,
    private val thumbnailBytes: Int,
) : ImageCodec,
    ThumbnailMaker {
    @Inject
    constructor() : this(PhotoSizing.MAX_SOURCE_BYTES, PhotoSizing.MAX_OUTPUT_BYTES, ThumbnailSpec.MAX_SIDE, ThumbnailSpec.MAX_BYTES)

    override fun reencode(source: InputStream, sizeHint: Long?, geometry: ImageGeometry, quality: MediaQuality): ReencodeOutcome {
        val encoding = PhotoSizing.photo(if (geometry == ImageGeometry.Whistle) MediaQuality.STANDARD else quality)
        val read = when (val result = readPickedImage(source, sizeHint, maxSourceBytes)) {
            is SourceRead.Refused -> return ReencodeOutcome.Refused(result.reason)
            is SourceRead.Bytes -> result
        }
        return try {
            if (AnimatedImages.isAnimated(read.bytes, read.length, read.format)) {
                ReencodeOutcome.Refused(ReencodeRefusal.ANIMATED)
            } else {
                decodeAndEncode(read, geometry, encoding)
            }
        } catch (e: RuntimeException) {
            ReencodeOutcome.Refused(ReencodeRefusal.UNDECODABLE)
        } catch (e: OutOfMemoryError) {
            ReencodeOutcome.Refused(ReencodeRefusal.UNDECODABLE)
        } finally {
            read.bytes.fill(0)
        }
    }

    private fun decodeAndEncode(read: SourceRead.Bytes, geometry: ImageGeometry, encoding: PhotoSizing.Photo): ReencodeOutcome {
        return Data.makeFromBytes(read.bytes, 0, read.length).use { data ->
            Codec.makeFromData(data).use { codec ->
                val origin = codec.encodedOrigin
                val shownWidth = if (origin.swapsWidthHeight()) codec.height else codec.width
                val shownHeight = if (origin.swapsWidthHeight()) codec.width else codec.height
                PhotoSizing.refusalOf(shownWidth, shownHeight, mediaTypeOf(codec.encodedImageFormat), read.format, codec.frameCount > 1)
                    ?.let { return ReencodeOutcome.Refused(it) }
                val box = PhotoSizing.boxOf(shownWidth, shownHeight, geometry, encoding.maxLongEdge)
                    ?: return ReencodeOutcome.Refused(ReencodeRefusal.TOO_NARROW)

                val hasAlpha = !codec.isOpaque
                Bitmap().use { bitmap ->
                    bitmap.allocPixels(ImageInfo(codec.width, codec.height, ColorType.N32, ColorAlphaType.UNPREMUL, ColorSpace.sRGB))
                    codec.readPixels(bitmap)
                    bitmap.setImmutable()
                    Image.makeFromBitmap(bitmap).use { stored ->
                        Surface.makeRasterN32Premul(box.width, box.height).use { surface ->
                            surface.canvas.apply {
                                translate(-box.cropLeft.toFloat(), -box.cropTop.toFloat())
                                scale(box.scaledWidth / shownWidth.toFloat(), box.scaledHeight / shownHeight.toFloat())
                                concat(origin.toMatrix(codec.width, codec.height))
                                drawImageRect(stored, Rect.makeWH(stored.width.toFloat(), stored.height.toFloat()), Rect.makeWH(stored.width.toFloat(), stored.height.toFloat()), SAMPLING, null, true)
                            }
                            write(surface.makeImageSnapshot(), hasAlpha, encoding)
                        }
                    }
                }
            }
        }
    }

    private fun write(drawn: Image, png: Boolean, encoding: PhotoSizing.Photo): ReencodeOutcome {
        val buffer = CappedBuffer(maxOutputBytes)
        try {
            val encoded = if (png) {
                drawn.encodeToData(EncodedImageFormat.PNG, PNG_QUALITY)
            } else {
                drawn.encodeToData(EncodedImageFormat.JPEG, encoding.jpegQuality)
            }
            val bytes = encoded?.use { it.bytes }
            if (bytes == null) {
                drawn.close()
                return ReencodeOutcome.Refused(ReencodeRefusal.ENCODE_FAILED)
            }
            try {
                if (png) buffer.write(bytes, 0, bytes.size) else bytes.writeWithoutProfile(buffer)
            } finally {
                bytes.fill(0)
            }
        } catch (e: IOException) {
            drawn.close()
            buffer.zero()
            return ReencodeOutcome.Refused(if (buffer.exceeded) ReencodeRefusal.OUTPUT_TOO_LARGE else ReencodeRefusal.ENCODE_FAILED)
        } catch (e: RuntimeException) {
            drawn.close()
            buffer.zero()
            return ReencodeOutcome.Refused(ReencodeRefusal.ENCODE_FAILED)
        } catch (e: Throwable) {
            drawn.close()
            buffer.zero()
            throw e
        }
        val mediaType = if (png) SniffedType.PNG.mediaType else SniffedType.JPEG.mediaType
        return ReencodeOutcome.Reencoded(mediaType, drawn.width, drawn.height, SkiaRaster(drawn), buffer.detach())
    }

    override fun decodeFrame(bytes: ByteArray, maxEdge: Int): OwnedRaster? = try {
        Image.makeFromEncoded(bytes).let(::SkiaRaster)
    } catch (e: RuntimeException) {
        null
    } catch (e: OutOfMemoryError) {
        null
    }

    override fun thumbnail(image: Raster): ThumbnailOutcome {
        val picture = (image as SkiaRaster).image
        val (width, height) = PhotoSizing.fitLongEdge(picture.width, picture.height, thumbnailSide)
        return try {
            Surface.makeRasterN32Premul(width, height).use { surface ->
                surface.canvas.drawImageRect(
                    picture,
                    Rect.makeWH(picture.width.toFloat(), picture.height.toFloat()),
                    Rect.makeWH(width.toFloat(), height.toFloat()),
                    SAMPLING,
                    null,
                    true,
                )
                surface.makeImageSnapshot().use { scaled -> narrowestThumbnail(scaled) }
            }
        } catch (e: RuntimeException) {
            ThumbnailOutcome.None
        } catch (e: OutOfMemoryError) {
            ThumbnailOutcome.None
        }
    }

    private fun narrowestThumbnail(scaled: Image): ThumbnailOutcome {
        for (quality in ThumbnailSpec.QUALITIES) {
            val data = scaled.encodeToData(EncodedImageFormat.JPEG, quality) ?: return ThumbnailOutcome.None
            val jpeg = data.use { it.bytes }
            val output = ByteArrayOutputStream(jpeg.size)
            try {
                jpeg.writeWithoutProfile(output)
            } catch (e: IOException) {
                return ThumbnailOutcome.None
            } finally {
                jpeg.fill(0)
            }
            val clean = output.toByteArray()
            val check = ContainerMetadataGuard.checkImage(clean)
            if (check is GuardResult.Rejected) return ThumbnailOutcome.Rejected(check.found)
            if (clean.size > thumbnailBytes) continue
            val frame = MediaSniffer.jpegFrame(clean) ?: return ThumbnailOutcome.None
            if (!frame.baseline || frame.width !in 1..thumbnailSide || frame.height !in 1..thumbnailSide) return ThumbnailOutcome.None
            return ThumbnailOutcome.Made(clean)
        }
        return ThumbnailOutcome.None
    }

    private companion object {
        val SAMPLING = FilterMipmap(FilterMode.LINEAR, MipmapMode.LINEAR)

        /** PNG is lossless: the quality is ignored. */
        const val PNG_QUALITY = 100

        const val PIECE_BYTES = 4_096

        /** Writes this JPEG to [out] without the ICC profile segments Skia may add, in the pieces the stream holds a header across. */
        fun ByteArray.writeWithoutProfile(out: OutputStream) {
            val dropping = IccProfileDroppingStream(out)
            for (start in indices step PIECE_BYTES) dropping.write(this, start, minOf(PIECE_BYTES, size - start))
            dropping.finish()
        }
    }
}

/** The media type a Skia format is stored as, or null for one the app does not take. */
internal fun mediaTypeOf(format: EncodedImageFormat): String? = when (format) {
    EncodedImageFormat.JPEG -> SniffedType.JPEG.mediaType
    EncodedImageFormat.PNG -> SniffedType.PNG.mediaType
    EncodedImageFormat.GIF -> SniffedType.GIF.mediaType
    EncodedImageFormat.WEBP -> SniffedType.WEBP.mediaType
    EncodedImageFormat.HEIF -> SniffedType.HEIF.mediaType
    else -> null
}

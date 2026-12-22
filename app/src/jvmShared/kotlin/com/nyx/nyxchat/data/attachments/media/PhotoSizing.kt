package com.nyx.nyxchat.data.attachments.media

import com.nyx.nyxchat.data.attachments.crypto.SniffedType
import com.nyx.nyxchat.domain.attachment.model.MediaQuality

/**
 * The sizes and limits of a re-encoded photo (`docs/protocols/attachments.md`, "On the device"), which every platform's
 * [ImageCodec] follows. Pure.
 */
internal object PhotoSizing {
    /** How a photo is encoded: its long edge at most [maxLongEdge] px, a JPEG at [jpegQuality]. */
    data class Photo(val maxLongEdge: Int, val jpegQuality: Int)

    fun photo(quality: MediaQuality): Photo = when (quality) {
        MediaQuality.STANDARD -> Photo(MAX_LONG_EDGE, JPEG_QUALITY)
        MediaQuality.HD -> Photo(HD_PHOTO_LONG_EDGE, HD_JPEG_QUALITY)
    }

    /** The long edge of every re-encoded photo in a direct or group conversation, at most. */
    const val MAX_LONG_EDGE = 2_560

    /** The long edge of every re-encoded photo in a whistle thread, exactly. */
    const val WHISTLE_LONG_EDGE = 2_048

    /** A whistle photo's short edge is a multiple of this, at least once. */
    const val WHISTLE_SHORT_EDGE_STEP = 64

    /** The most pixels a source's header may name: 100 MP. */
    const val MAX_SOURCE_PIXELS = 100_000_000L

    /** The most a source may hold in memory while it is decoded. */
    const val MAX_SOURCE_BYTES = 64 * 1024 * 1024

    /** The most a re-encoded photo may come to: 10 MiB. */
    const val MAX_OUTPUT_BYTES = 10 * 1024 * 1024

    /** The JPEG quality of a [MediaQuality.STANDARD] photo. */
    const val JPEG_QUALITY = 82

    /** The long edge of an [MediaQuality.HD] photo: 4K UHD. */
    const val HD_PHOTO_LONG_EDGE = 3_840

    /** The JPEG quality of an [MediaQuality.HD] photo. */
    const val HD_JPEG_QUALITY = 92

    /** The still-image formats a picked photo may be, by its bytes. */
    val STILL_FORMATS = setOf(SniffedType.JPEG, SniffedType.PNG, SniffedType.GIF, SniffedType.WEBP, SniffedType.HEIF, SniffedType.AVIF)

    /**
     * Why a header of [width] × [height], which the decoder calls [mimeType], may not be
     * re-encoded as the [format] its bytes sniffed as, or null when it may.
     */
    fun refusalOf(width: Int, height: Int, mimeType: String?, format: SniffedType, animated: Boolean): ReencodeRefusal? = when {
        width <= 0 || height <= 0 -> ReencodeRefusal.UNDECODABLE
        !decodesAs(format, mimeType) -> ReencodeRefusal.NOT_AN_IMAGE
        animated -> ReencodeRefusal.ANIMATED
        width.toLong() * height > MAX_SOURCE_PIXELS -> ReencodeRefusal.TOO_MANY_PIXELS
        else -> null
    }

    /**
     * Whether the decoder's [mimeType] is the [format] the bytes sniffed as. HEIF and AVIF share
     * one container, whose brands writers order either way, so each stands for the other.
     */
    private fun decodesAs(format: SniffedType, mimeType: String?): Boolean = when (format) {
        SniffedType.HEIF, SniffedType.AVIF -> mimeType == SniffedType.HEIF.mediaType || mimeType == SniffedType.AVIF.mediaType
        else -> mimeType == format.mediaType
    }

    /**
     * Where a picture shown as [width] × [height] goes under [geometry]: the size it is scaled
     * to, then the part of that kept, centred, at [OutputBox.cropLeft], [OutputBox.cropTop].
     * Null when the whistle geometry's short edge would come to less than one step of 64 px.
     * [ImageGeometry.Chat] brings the long edge to at most [maxLongEdge]; the whistle geometry
     * has its own and ignores it.
     */
    fun boxOf(width: Int, height: Int, geometry: ImageGeometry, maxLongEdge: Int = MAX_LONG_EDGE): OutputBox? = when (geometry) {
        ImageGeometry.Chat -> fitLongEdge(width, height, maxLongEdge).let { (w, h) -> OutputBox(w, h, w, h) }
        ImageGeometry.Whistle -> {
            val long = maxOf(width, height)
            val scaledShort = maxOf(1L, (minOf(width, height).toLong() * WHISTLE_LONG_EDGE + long / 2) / long).toInt()
            val croppedShort = scaledShort / WHISTLE_SHORT_EDGE_STEP * WHISTLE_SHORT_EDGE_STEP
            when {
                croppedShort == 0 -> null
                width >= height -> OutputBox(WHISTLE_LONG_EDGE, scaledShort, WHISTLE_LONG_EDGE, croppedShort)
                else -> OutputBox(scaledShort, WHISTLE_LONG_EDGE, croppedShort, WHISTLE_LONG_EDGE)
            }
        }
    }

    /**
     * [width] × [height] with its long edge brought to at most [maxLongEdge], the aspect kept and
     * the short edge rounded, never below one pixel. An image within it keeps its size.
     */
    fun fitLongEdge(width: Int, height: Int, maxLongEdge: Int): Pair<Int, Int> {
        val long = maxOf(width, height)
        if (long <= maxLongEdge) return width to height
        val short = maxOf(1L, (minOf(width, height).toLong() * maxLongEdge + long / 2) / long).toInt()
        return if (width >= height) maxLongEdge to short else short to maxLongEdge
    }
}

/**
 * Where a picture goes under an [ImageGeometry]: it is scaled to [scaledWidth] × [scaledHeight],
 * then [width] × [height] of that is kept, centred. Uncropped when the two are the same.
 */
internal data class OutputBox(val scaledWidth: Int, val scaledHeight: Int, val width: Int, val height: Int) {
    val isCropped: Boolean get() = width != scaledWidth || height != scaledHeight
    val cropLeft: Int get() = (scaledWidth - width) / 2
    val cropTop: Int get() = (scaledHeight - height) / 2
}

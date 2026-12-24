package com.nyx.nyxchat.data.attachments.decode

import com.nyx.nyxchat.data.attachments.crypto.SniffedType
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer

/**
 * The decode caps of the attachments protocol. Every one of them is checked before any pixel is allocated:
 * the byte caps while the input is read, the others against the dimensions in the header.
 */
internal object DecodeLimits {

    /** The longest side the header of an image may name. */
    const val MAX_SIDE = 16_384

    /** The most pixels the header of an image may name: 50 MP. */
    const val MAX_PIXELS = 50_000_000L

    /**
     * The most encoded bytes of an image. A Nyx sender produces at most 10 MiB; anything
     * larger is not an image a Nyx app made, and is refused before it fills the decoder's memory.
     */
    const val IMAGE_MAX_BYTES = 16 * 1024 * 1024

    /** A thumbnail: JPEG only, at most 2 048 bytes and 128 px per side. */
    const val THUMBNAIL_MAX_BYTES = 2_048
    const val THUMBNAIL_MAX_SIDE = 128

    /** A link preview's thumbnail: JPEG only, at most 32 768 bytes and 256 px per side. */
    const val LINK_PREVIEW_MAX_BYTES = 32_768
    const val LINK_PREVIEW_MAX_SIDE = 256

    /** ARGB_8888. */
    const val BYTES_PER_PIXEL = 4
}

/** What is decoded, with its own caps. */
enum class DecodeKind(internal val code: Int, internal val maxInputBytes: Int, internal val maxSide: Int) {
    /** A received image, shown in a bubble or the viewer. */
    IMAGE(1, DecodeLimits.IMAGE_MAX_BYTES, DecodeLimits.MAX_SIDE),

    /** A descriptor's thumbnail, shown until the image itself is there. */
    THUMBNAIL(2, DecodeLimits.THUMBNAIL_MAX_BYTES, DecodeLimits.THUMBNAIL_MAX_SIDE),

    /** A link preview's thumbnail a sender built and a receiver got: JPEG only, 32 768 bytes and 256 px. */
    LINK_PREVIEW(3, DecodeLimits.LINK_PREVIEW_MAX_BYTES, DecodeLimits.LINK_PREVIEW_MAX_SIDE),

    /**
     * One frame of a sanitized animation, split into a standalone GIF, WebP or PNG still by the app
     * and decoded at its own size. Like an image it takes the image caps; unlike one it is refused
     * when the bytes are themselves animated.
     */
    ANIMATION_FRAME(4, DecodeLimits.IMAGE_MAX_BYTES, DecodeLimits.MAX_SIDE),
    ;

    /** Whether only JPEG may be decoded as this kind. */
    internal val jpegOnly: Boolean get() = this == THUMBNAIL || this == LINK_PREVIEW

    internal companion object {
        fun of(code: Int): DecodeKind? = entries.firstOrNull { it.code == code }
    }
}

/**
 * The formats the isolated decoder takes. A peer's still image renders as [JPEG] or [PNG]; [GIF] and
 * [WEBP] are the sanitized animations whose first frame is decoded, for a person who has turned
 * animations off, and the stills their frames are split into. [WEBP] is also the picture of a page this
 * phone previews itself. HEIF is not among them.
 */
enum class ImageFormat(
    internal val code: Int,
    internal val mediaType: String,
    internal val sniffedType: SniffedType,
    internal val isAnimation: Boolean = false,
) {
    JPEG(1, "image/jpeg", SniffedType.JPEG),
    PNG(2, "image/png", SniffedType.PNG),
    GIF(3, "image/gif", SniffedType.GIF, isAnimation = true),
    WEBP(4, "image/webp", SniffedType.WEBP, isAnimation = true),
    ;

    internal companion object {
        fun of(code: Int): ImageFormat? = entries.firstOrNull { it.code == code }

        /** The format bytes sniffed as [type] may be decoded as, or null when they may not. */
        fun of(type: SniffedType): ImageFormat? = entries.firstOrNull { it.sniffedType == type && !it.isAnimation }

        /** The format the first frame of a sanitized animation sniffed as [type] is decoded as, or null. */
        fun firstFrameOf(type: SniffedType): ImageFormat? = entries.firstOrNull { it.sniffedType == type }
    }
}

/** A width and a height in pixels. */
internal data class PixelSize(val width: Int, val height: Int)

/**
 * One decode: what the bytes are, and the box the result has to fit in, usually the display size.
 * The result keeps the aspect ratio and is never larger than the image.
 */
internal data class DecodeRequest(val kind: DecodeKind, val format: ImageFormat, val targetWidth: Int, val targetHeight: Int) {

    /** Why the service would refuse this request whatever the bytes, or null when it would not. */
    fun problem(): DecodeStatus? = when {
        targetWidth !in 1..DecodeLimits.MAX_SIDE || targetHeight !in 1..DecodeLimits.MAX_SIDE -> DecodeStatus.BAD_REQUEST
        targetWidth.toLong() * targetHeight > DecodeLimits.MAX_PIXELS -> DecodeStatus.BAD_REQUEST
        kind.jpegOnly && format != ImageFormat.JPEG -> DecodeStatus.REFUSED_FORMAT
        else -> null
    }

    /** The widest and the tallest a decoded result may be: the target, and the kind's cap. */
    val maxWidth: Int get() = minOf(targetWidth, kind.maxSide)
    val maxHeight: Int get() = minOf(targetHeight, kind.maxSide)

    /**
     * The size an image of [width] × [height] decodes to: the image itself when it fits the target,
     * otherwise scaled down to fit it, rounding down and never below one pixel.
     */
    fun outputSize(width: Int, height: Int): PixelSize = when {
        width <= targetWidth && height <= targetHeight -> PixelSize(width, height)
        // The width limits the scale: targetWidth / width <= targetHeight / height.
        width.toLong() * targetHeight >= height.toLong() * targetWidth ->
            PixelSize(targetWidth, maxOf(1L, height.toLong() * targetWidth / width).toInt())
        else -> PixelSize(maxOf(1L, width.toLong() * targetHeight / height).toInt(), targetHeight)
    }

    /**
     * Why a header of [width] × [height] with [mimeType] may not be decoded for this request, or
     * null when it may.
     */
    fun headerProblem(width: Int, height: Int, mimeType: String?, animated: Boolean): DecodeStatus? = when {
        width <= 0 || height <= 0 -> DecodeStatus.UNDECODABLE
        mimeType != format.mediaType || (animated && (!format.isAnimation || kind == DecodeKind.ANIMATION_FRAME)) -> DecodeStatus.REFUSED_FORMAT
        width > kind.maxSide || height > kind.maxSide -> DecodeStatus.REFUSED_DIMENSIONS
        width.toLong() * height > DecodeLimits.MAX_PIXELS -> DecodeStatus.REFUSED_DIMENSIONS
        else -> null
    }

    companion object
}

/** The status in a [ReplyHeader]: the pixels follow, or why there are none. */
internal enum class DecodeStatus(val code: Int, val failure: DecodeFailure?) {
    OK(0, null),
    REFUSED_FORMAT(1, DecodeFailure.REFUSED_FORMAT),
    REFUSED_SIZE(2, DecodeFailure.REFUSED_SIZE),
    REFUSED_DIMENSIONS(3, DecodeFailure.REFUSED_DIMENSIONS),
    UNDECODABLE(4, DecodeFailure.UNDECODABLE),
    BAD_REQUEST(5, DecodeFailure.BAD_REQUEST),
    ;

    companion object {
        fun of(code: Int): DecodeStatus? = entries.firstOrNull { it.code == code }
    }
}

/**
 * The fixed header of every reply: [MAGIC], the status code, the width and the height of the
 * pixels, and their byte count, as five big-endian ints. A refusal carries zeros after its status.
 *
 * The values are kept as they arrived; [failureFor] is the check the app makes before it trusts
 * them, because the process that wrote them decodes bytes a peer chose.
 */
internal data class ReplyHeader(val magic: Int, val statusCode: Int, val width: Int, val height: Int, val byteCount: Int) {

    fun writeTo(output: OutputStream) {
        val bytes = ByteBuffer.allocate(SIZE)
            .putInt(magic)
            .putInt(statusCode)
            .putInt(width)
            .putInt(height)
            .putInt(byteCount)
            .array()
        output.write(bytes)
    }

    /**
     * Why this header cannot answer [request], or null when the pixels it announces may be read:
     * a wrong magic, an unknown status, a refusal, or pixels the request did not ask for (wider or
     * taller than it allows, or a byte count other than `width × height × 4`).
     */
    fun failureFor(request: DecodeRequest): DecodeFailure? {
        if (magic != MAGIC) return DecodeFailure.BAD_REPLY
        val status = DecodeStatus.of(statusCode) ?: return DecodeFailure.BAD_REPLY
        status.failure?.let { return it }
        if (width !in 1..request.maxWidth || height !in 1..request.maxHeight) return DecodeFailure.BAD_REPLY
        if (byteCount.toLong() != width.toLong() * height * DecodeLimits.BYTES_PER_PIXEL) return DecodeFailure.BAD_REPLY
        return null
    }

    companion object {
        /** "NYXD". */
        const val MAGIC = 0x4E595844

        /** Five ints. */
        const val SIZE = 20

        fun pixels(width: Int, height: Int) = ReplyHeader(MAGIC, DecodeStatus.OK.code, width, height, width * height * DecodeLimits.BYTES_PER_PIXEL)

        fun refusal(status: DecodeStatus) = ReplyHeader(MAGIC, status.code, 0, 0, 0)

        /** The header at the start of [input], or null when the input ends before a whole header. */
        fun readFrom(input: InputStream): ReplyHeader? {
            val bytes = ByteArray(SIZE)
            if (!input.readFully(bytes)) return null
            val buffer = ByteBuffer.wrap(bytes)
            return ReplyHeader(buffer.int, buffer.int, buffer.int, buffer.int, buffer.int)
        }
    }
}

/** Fills [target] from this stream; false when the stream ends first. */
internal fun InputStream.readFully(target: ByteArray): Boolean {
    var filled = 0
    while (filled < target.size) {
        val count = read(target, filled, target.size - filled)
        if (count < 0) return false
        filled += count
    }
    return true
}

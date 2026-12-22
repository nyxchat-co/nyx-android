package com.nyx.nyxchat.data.attachments.media

import com.nyx.nyxchat.domain.attachment.model.MediaQuality
import com.nyx.nyxchat.domain.model.ConversationType
import java.io.InputStream

/** A decoded picture the platform holds. */
interface Raster {
    val width: Int
    val height: Int
}

/** A [Raster] whose caller owns the pixels: [close] releases them. */
interface OwnedRaster :
    Raster,
    AutoCloseable

/**
 * How a re-encoded photo is sized (`docs/protocols/attachments.md`, "On the device"), chosen from the conversation it
 * goes into ([forConversation]).
 */
sealed interface ImageGeometry {
    /** Direct, group and note-to-self conversations: the long edge brought down to at most 2 560 px, the aspect kept. */
    data object Chat : ImageGeometry

    /**
     * Whistle threads: scaled, up or down, to a long edge of exactly 2 048 px, then the short edge
     * centre-cropped down to a multiple of 64 px, so neither a screen's resolution nor a sensor's
     * aspect ratio survives into the output or the descriptor's `width` and `height`.
     */
    data object Whistle : ImageGeometry

    companion object {
        /** The geometry of a conversation of [type]; a type that is not known gets the whistle's, the stricter one. */
        fun forConversation(type: ConversationType?): ImageGeometry = when (type) {
            ConversationType.DIRECT, ConversationType.GROUP, ConversationType.NOTE_TO_SELF -> Chat
            ConversationType.WHISTLE, null -> Whistle
        }
    }
}

/** Why a picked image was not re-encoded. Neither kind of item is ever sent with the source's own bytes. */
enum class ReencodeRefusal {
    /**
     * Not a still-image format by its bytes (JPEG, PNG, GIF, WebP, HEIF or AVIF), or one the decoder
     * reads as another: it is not a photo.
     */
    NOT_AN_IMAGE,

    /**
     * An animated GIF, WebP or PNG, or what the decoder reports as animated: the attachments protocol sends it as a
     * file, which the caller decides before the item exists.
     */
    ANIMATED,

    /** More than `MAX_SOURCE_BYTES` to read into memory. */
    SOURCE_TOO_LARGE,

    /** The header names more than `MAX_SOURCE_PIXELS`; nothing was allocated for its pixels. */
    TOO_MANY_PIXELS,

    /** The decoder could not read it (HEIF below API 28 and AVIF below API 31 included), or ran out of memory. */
    UNDECODABLE,

    /**
     * At the whistle geometry's long edge of 2 048 px the short edge would come to less than 64 px
     * (an aspect beyond 32:1), which no crop down to a multiple of 64 can keep.
     */
    TOO_NARROW,

    /** The output came to more than `MAX_OUTPUT_BYTES`. */
    OUTPUT_TOO_LARGE,

    /** The encoder failed, or ran out of memory. */
    ENCODE_FAILED,
}

/** What re-encoding one picked image came to. */
sealed interface ReencodeOutcome {
    /**
     * [encoded] holds the picture as [mediaType], [width] × [height]. [raster] is what was written,
     * kept for the thumbnail, and carries no gain map; it can be released as soon as the thumbnail
     * is made. [close] releases it and zeroes [encoded].
     */
    class Reencoded(val mediaType: String, val width: Int, val height: Int, val raster: OwnedRaster, val encoded: EncodedImage) :
        ReencodeOutcome,
        AutoCloseable {
        override fun close() {
            raster.close()
            encoded.close()
        }
    }

    /** Nothing was kept: what was read or written of it is zeroed. */
    data class Refused(val reason: ReencodeRefusal) : ReencodeOutcome
}

/** What making a thumbnail came to. */
sealed interface ThumbnailOutcome {
    /** A baseline JPEG of at most [ThumbnailSpec.MAX_BYTES] bytes and [ThumbnailSpec.MAX_SIDE] px a side. */
    class Made(val jpeg: ByteArray) : ThumbnailOutcome

    /** It did not fit at any quality, or the encoder failed: the item goes without one. */
    data object None : ThumbnailOutcome

    /** [ContainerMetadataGuard] found [found] in what the encoder wrote: the encoder regressed. */
    data class Rejected(val found: String) : ThumbnailOutcome
}

/**
 * Decodes a photo the user picked and writes it again, so that none of the original's metadata (EXIF
 * with GPS, XMP, MakerNotes, comments, the embedded thumbnail, the ICC profile) leaves it: only decoded
 * pixels are encoded. The Android one is `ImageReencoder`, the desktop one `SkiaImageCodec`.
 */
interface ImageCodec {
    /**
     * Re-encodes [source], whose provider says it is [sizeHint] bytes long (or nothing), to
     * [geometry], at [quality]. Reads [source] to its end unless it is refused first; the caller closes it.
     */
    fun reencode(
        source: InputStream,
        sizeHint: Long?,
        geometry: ImageGeometry = ImageGeometry.Chat,
        quality: MediaQuality = MediaQuality.STANDARD,
    ): ReencodeOutcome
}

/** Makes the thumbnail of a re-encoded photo; [image] stays the caller's. */
interface ThumbnailMaker {
    fun thumbnail(image: Raster): ThumbnailOutcome

    /** The first frame of [bytes], an encoded image, decoded at most [maxEdge] px on its long edge; null when it does not decode. The caller closes it. */
    fun decodeFrame(bytes: ByteArray, maxEdge: Int): OwnedRaster?
}

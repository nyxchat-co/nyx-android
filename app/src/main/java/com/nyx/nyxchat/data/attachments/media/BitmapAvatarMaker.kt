package com.nyx.nyxchat.data.attachments.media

import android.graphics.Bitmap
import java.io.InputStream
import javax.inject.Inject

/**
 * The profile picture made from a photo the user picked: re-encoded by [ImageReencoder] (their own
 * file, decoded in this process, the orientation applied and every piece of metadata left behind),
 * cut to the centre square, and written by [Thumbnailer.forLinkPreview] as a baseline JPEG of at
 * most 256 px and 32 768 bytes. That is the same object a link preview's thumbnail is, so a
 * receiver checks and decodes it the same way. Null when any step refuses. Nothing here logs.
 */
class BitmapAvatarMaker internal constructor(
    private val reencoder: ImageReencoder,
    private val thumbnailer: Thumbnailer,
) : AvatarMaker {
    @Inject
    constructor(reencoder: ImageReencoder) : this(reencoder, Thumbnailer.forLinkPreview())

    /** The picture [source] holds, which the provider says is [sizeHint] bytes long, or null. The caller closes [source]. */
    override fun make(source: InputStream, sizeHint: Long?): ByteArray? {
        val outcome = reencoder.reencode(source, sizeHint) as? ReencodeOutcome.Reencoded ?: return null
        return outcome.use { squareJpegOf(it.raster.toBitmap()) }
    }

    /** The JPEG of [bitmap]'s centre square; [bitmap] stays the caller's. */
    internal fun squareJpegOf(bitmap: Bitmap): ByteArray? {
        val side = minOf(bitmap.width, bitmap.height)
        val square = if (bitmap.width == bitmap.height) bitmap else Bitmap.createBitmap(bitmap, (bitmap.width - side) / 2, (bitmap.height - side) / 2, side, side)
        try {
            return (thumbnailer.thumbnail(square) as? ThumbnailOutcome.Made)?.jpeg
        } finally {
            if (square !== bitmap) square.recycle()
        }
    }
}

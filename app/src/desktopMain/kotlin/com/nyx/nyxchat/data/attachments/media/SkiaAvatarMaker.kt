package com.nyx.nyxchat.data.attachments.media

import com.nyx.nyxchat.domain.attachment.model.MediaQuality
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import java.io.InputStream
import javax.inject.Inject

/** The profile picture on the desktop: the photo re-encoded as the chat photos are, cropped to its centre square and shrunk to a baseline JPEG that fits. */
class SkiaAvatarMaker internal constructor(private val codec: SkiaImageCodec) : AvatarMaker {
    @Inject
    constructor() : this(SkiaImageCodec(PhotoSizing.MAX_SOURCE_BYTES, PhotoSizing.MAX_OUTPUT_BYTES, ThumbnailSpec.LINK_PREVIEW_MAX_SIDE, ThumbnailSpec.LINK_PREVIEW_MAX_BYTES))

    override fun make(source: InputStream, sizeHint: Long?): ByteArray? {
        val outcome = codec.reencode(source, sizeHint, ImageGeometry.Chat, MediaQuality.STANDARD) as? ReencodeOutcome.Reencoded ?: return null
        return outcome.use { squareJpegOf(it.raster as SkiaRaster) }
    }

    private fun squareJpegOf(raster: SkiaRaster): ByteArray? {
        val picture = raster.image
        val side = minOf(picture.width, picture.height)
        val left = (picture.width - side) / 2f
        val top = (picture.height - side) / 2f
        return Surface.makeRasterN32Premul(side, side).use { surface ->
            surface.canvas.drawImageRect(
                picture,
                Rect.makeXYWH(left, top, side.toFloat(), side.toFloat()),
                Rect.makeWH(side.toFloat(), side.toFloat()),
                FilterMipmap(FilterMode.LINEAR, MipmapMode.NONE),
                null,
                true,
            )
            surface.makeImageSnapshot().use { square -> (codec.thumbnail(SkiaRaster(square)) as? ThumbnailOutcome.Made)?.jpeg }
        }
    }
}

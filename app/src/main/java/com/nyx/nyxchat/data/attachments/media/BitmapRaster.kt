package com.nyx.nyxchat.data.attachments.media

import android.graphics.Bitmap

/** [bitmap] as a [Raster]; closing it recycles the bitmap. */
internal class BitmapRaster(val bitmap: Bitmap) : OwnedRaster {
    override val width: Int get() = bitmap.width
    override val height: Int get() = bitmap.height

    override fun close() = bitmap.recycle()
}

/** The bitmap of a raster this module made; a raster of any other kind is a bug. */
internal fun Raster.toBitmap(): Bitmap = (this as BitmapRaster).bitmap

package com.nyx.nyxchat.ui.common

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.nyx.nyxchat.domain.qr.QrMatrix
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** A QR code drawn as ARGB pixels, [side] by [side]. */
class QrBitmap(val side: Int, val pixels: IntArray)

private const val BLACK = 0xFF000000.toInt()
private const val WHITE = 0xFFFFFFFF.toInt()

suspend fun QrMatrix.toBitmap(dispatcher: CoroutineDispatcher): QrBitmap = withContext(dispatcher) {
    val pixels = IntArray(side * side)
    for (y in 0 until side) {
        for (x in 0 until side) pixels[y * side + x] = if (get(x, y)) BLACK else WHITE
    }
    QrBitmap(side, pixels)
}

fun QrBitmap.toImageBitmap(): ImageBitmap {
    val bytes = ByteBuffer.allocate(pixels.size * 4).order(ByteOrder.LITTLE_ENDIAN).also { it.asIntBuffer().put(pixels) }.array()
    return Image.makeRaster(ImageInfo(side, side, ColorType.BGRA_8888, ColorAlphaType.OPAQUE), bytes, side * 4).toComposeImageBitmap()
}

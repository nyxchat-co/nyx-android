package com.nyx.nyxchat.ui.platform

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.nyx.nyxchat.utils.PlatformView
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import kotlin.math.max
import kotlin.math.min

/** The picture of one video track: the newest frame it was given, drawn by [VideoTile]. A [mirrored] view shows our own camera as a mirror does. */
class FrameView(val mirrored: Boolean, val whole: Boolean = false) : PlatformView {
    var image: ImageBitmap? by mutableStateOf(null)
        private set

    /** How far the tile turns [image] clockwise when it draws it, 0, 90, 180 or 270; only a frame from [showBgra] is turned so. */
    var turn: Int by mutableStateOf(0)
        private set

    /** A frame whose buffer is not [width] by [height] RGBA is dropped. */
    fun show(width: Int, height: Int, rotation: Int, rgba: ByteArray) {
        if (width <= 0 || height <= 0 || rgba.size.toLong() != width.toLong() * height * 4) return
        val turned = RgbaFrame.rotate(rgba, width, height, rotation)
        val (w, h) = if (rotation % 180 == 0) width to height else height to width
        turn = 0
        image = Image.makeRaster(ImageInfo(w, h, ColorType.RGBA_8888, ColorAlphaType.OPAQUE), turned, w * 4).toComposeImageBitmap()
    }

    /** A frame of [width] by [height] in B, G, R, A order, drawn turned [rotation] degrees clockwise by the tile and not in its bytes. A buffer of another size is dropped. */
    fun showBgra(width: Int, height: Int, rotation: Int, bgra: ByteArray) {
        if (width <= 0 || height <= 0 || bgra.size.toLong() != width.toLong() * height * 4) return
        val frame = Image.makeRaster(ImageInfo(width, height, ColorType.BGRA_8888, ColorAlphaType.OPAQUE), bgra, width * 4).toComposeImageBitmap()
        turn = rotation
        image = frame
    }

    fun clear() {
        image = null
    }
}

/** Fills its box with the frame of [view], cropped to the box or, for a [FrameView.whole] view, shown whole; nothing while the view has no frame. */
@Composable
fun VideoTile(view: FrameView, modifier: Modifier = Modifier) {
    val image = view.image
    val turn = view.turn
    Canvas(modifier.clipToBounds()) {
        if (image == null) return@Canvas
        val sideways = turn % 180 != 0
        val shownWidth = if (sideways) image.height else image.width
        val shownHeight = if (sideways) image.width else image.height
        val fit = if (view.whole) min(size.width / shownWidth, size.height / shownHeight) else max(size.width / shownWidth, size.height / shownHeight)
        val center = Offset(size.width / 2, size.height / 2)
        scale(if (view.mirrored) -fit else fit, fit, pivot = center) {
            rotate(turn.toFloat(), pivot = center) {
                drawImage(image, Offset((size.width - image.width) / 2, (size.height - image.height) / 2))
            }
        }
    }
}

internal object RgbaFrame {
    /** [rgba], [width] by [height], turned clockwise by [degrees] (0, 90, 180 or 270). */
    fun rotate(rgba: ByteArray, width: Int, height: Int, degrees: Int): ByteArray {
        if (degrees % 360 == 0) return rgba
        val out = ByteArray(rgba.size)
        val turnedWidth = if (degrees % 180 == 0) width else height
        for (y in 0 until height) {
            for (x in 0 until width) {
                val (nx, ny) = when (degrees % 360) {
                    90 -> height - 1 - y to x
                    180 -> width - 1 - x to height - 1 - y
                    else -> y to width - 1 - x
                }
                System.arraycopy(rgba, (y * width + x) * 4, out, (ny * turnedWidth + nx) * 4, 4)
            }
        }
        return out
    }
}

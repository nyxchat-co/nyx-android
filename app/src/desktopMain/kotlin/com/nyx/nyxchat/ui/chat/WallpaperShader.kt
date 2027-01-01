package com.nyx.nyxchat.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Shader
import com.nyx.nyxchat.R
import com.nyx.nyxchat.resources.AndroidResources
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Matrix33
import org.jetbrains.skia.SamplingMode

@Composable
internal fun rememberWallpaperShader(tilePx: Float): Shader = remember(tilePx) {
    Image.makeFromEncoded(AndroidResources.open("drawable", R.drawable.chat_wallpaper).use { it.readBytes() }).use { wallpaperShader(it, tilePx) }
}

/** Of [picture] only the alpha, a quarter of its bytes: the wallpaper takes its colour from the tint. */
internal fun wallpaperShader(picture: Image, tilePx: Float): Shader {
    val alpha = Bitmap()
    alpha.allocPixels(ImageInfo(picture.width, picture.height, ColorType.ALPHA_8, ColorAlphaType.PREMUL))
    check(picture.readPixels(alpha)) { "The wallpaper cannot be read" }
    return Image.makeFromBitmap(alpha.setImmutable())
        .makeShader(FilterTileMode.REPEAT, FilterTileMode.REPEAT, SamplingMode.DEFAULT, Matrix33.makeScale(tilePx / picture.width))
}

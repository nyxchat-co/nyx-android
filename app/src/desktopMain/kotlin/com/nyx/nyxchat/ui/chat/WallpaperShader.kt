package com.nyx.nyxchat.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Shader
import com.nyx.nyxchat.R
import com.nyx.nyxchat.resources.AndroidResources
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.Matrix33
import org.jetbrains.skia.SamplingMode

@Composable
internal fun rememberWallpaperShader(tilePx: Float): Shader = remember(tilePx) {
    val image = Image.makeFromEncoded(AndroidResources.open("drawable", R.drawable.chat_wallpaper).use { it.readBytes() })
    image.makeShader(FilterTileMode.REPEAT, FilterTileMode.REPEAT, SamplingMode.DEFAULT, Matrix33.makeScale(tilePx / image.width))
}

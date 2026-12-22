package com.nyx.nyxchat.ui.chat

import android.graphics.Matrix
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.Shader
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.res.imageResource
import com.nyx.nyxchat.R

/** The wallpaper tile as a shader that repeats it, scaled to [tilePx] across. */
@Composable
internal fun rememberWallpaperShader(tilePx: Float): Shader {
    val tile = ImageBitmap.imageResource(R.drawable.chat_wallpaper)
    return remember(tile, tilePx) {
        ImageShader(tile, TileMode.Repeated, TileMode.Repeated).also { shader ->
            val scale = tilePx / tile.width
            shader.setLocalMatrix(Matrix().apply { setScale(scale, scale) })
        }
    }
}

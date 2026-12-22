package com.nyx.nyxchat.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.ui.theme.NyxTheme

private val TileSize = 400.dp

/** How strongly the wallpaper's lines show: the alpha of the content colour over the background. */
const val WALLPAPER_ALPHA_DARK = 0.07f
const val WALLPAPER_ALPHA_LIGHT = 0.08f

/**
 * The night-doodle wallpaper: one tile repeated over the whole area, fixed to the screen so it
 * does not move with the messages. It is drawn in the theme's content colour at
 * [WALLPAPER_ALPHA_DARK] or [WALLPAPER_ALPHA_LIGHT], under everything the chat draws.
 */
@Composable
fun Modifier.chatWallpaper(enabled: Boolean): Modifier {
    if (!enabled) return this
    val colors = NyxTheme.colors
    val tilePx = with(LocalDensity.current) { TileSize.toPx() }
    val alpha = if (colors.isDark) WALLPAPER_ALPHA_DARK else WALLPAPER_ALPHA_LIGHT
    val shader = rememberWallpaperShader(tilePx)
    val paint = remember(shader, colors.content, alpha) {
        Paint().apply {
            this.shader = shader
            colorFilter = ColorFilter.tint(colors.content.copy(alpha = alpha), BlendMode.SrcIn)
        }
    }
    return drawBehind {
        drawIntoCanvas { it.drawRect(0f, 0f, size.width, size.height, paint) }
    }
}

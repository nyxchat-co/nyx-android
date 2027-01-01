package com.nyx.nyxchat.ui.chat

import com.nyx.nyxchat.R
import com.nyx.nyxchat.resources.AndroidResources
import org.jetbrains.skia.BlendMode
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorFilter
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Matrix33
import org.jetbrains.skia.Paint
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Shader
import org.jetbrains.skia.Surface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class WallpaperShaderTest {

    private val picture = Image.makeFromEncoded(AndroidResources.open("drawable", R.drawable.chat_wallpaper).use { it.readBytes() })

    @Test
    fun `the tinted wallpaper is the one of the full picture`() {
        val full = picture.makeShader(FilterTileMode.REPEAT, FilterTileMode.REPEAT, SamplingMode.DEFAULT, Matrix33.makeScale(TILE / picture.width))

        val expected = tinted(full)
        val actual = tinted(wallpaperShader(picture, TILE))

        assertTrue("the wallpaper draws something", expected.toSet().size > 8)
        assertEquals(0, expected.indices.count { abs(expected[it] - actual[it]) > 1 })
    }

    /** Skia gives the colour of the paint to a picture of alpha alone, and to no other. */
    @Test
    fun `the wallpaper is held as alpha alone`() {
        val pixels = drawn(wallpaperShader(picture, TILE)) { color = 0xFFFF0000.toInt() }.chunked(4)

        assertTrue("the paint does not colour the wallpaper", pixels.any { (red) -> red > 0 })
        assertTrue("the wallpaper has colours of its own", pixels.all { (_, green, blue) -> green == 0 && blue == 0 })
    }

    private fun tinted(shader: Shader) = drawn(shader) { colorFilter = ColorFilter.makeBlend(0x80F0C080.toInt(), BlendMode.SRC_IN) }

    /** The channels of a square a little larger than one tile, on black. */
    private fun drawn(shader: Shader, paint: Paint.() -> Unit): List<Int> {
        val surface = Surface.makeRaster(ImageInfo(SIDE, SIDE, ColorType.RGBA_8888, ColorAlphaType.PREMUL))
        surface.canvas.clear(0xFF000000.toInt())
        surface.canvas.drawPaint(Paint().apply { this.shader = shader }.apply(paint))
        return checkNotNull(surface.makeImageSnapshot().peekPixels()).buffer.bytes.map { it.toInt() and 0xFF }
    }

    private companion object {
        const val TILE = 400f
        const val SIDE = 440
    }
}

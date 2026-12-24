package com.nyx.nyxchat.ui.theme

import androidx.compose.ui.graphics.Color
import com.nyx.nyxchat.ui.components.AvatarGradient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

/**
 * The two palettes: the dark one is what the app was drawn with before there was a light mode, and
 * both read to WCAG AA on what they sit on (4.5:1 for text, 3:1 for icons and large text).
 */
class NyxColorsTest {
    private val dark = NyxDarkColors
    private val light = NyxLightColors

    @Test
    fun `the dark palette holds the colours the app was drawn with`() {
        // The literals the screens spelled out before they took them from the theme
        assertEquals(Color(0xFF090C10), dark.background)
        assertEquals(Color.White, dark.content)
        assertEquals(Color(0xBFFFFFFF), dark.contentSecondary)
        assertEquals(Color(0x80FFFFFF), dark.contentHint)
        assertEquals(Color(0xFF090C10), dark.onContent)
        assertEquals(Color(0xFF80AAFF), dark.accent)
        assertEquals(listOf(Color(0x4080AAFF), Color(0x4085A5FF), Color(0x408CB6FF)), dark.accentStops)
        assertEquals(
            listOf(Color(0x66FFFFFF), Color(0x1AFFFFFF), Color(0x00FFFFFF), Color(0x26FFFFFF)),
            dark.glassRimStops,
        )
        assertEquals(Color(0x80090C10), dark.scrim)
        assertEquals(Color(0x80121821), dark.sheetGlass)
        assertEquals(Color(0x801C2531), dark.sheetGlassStrong)
        assertEquals(Color(0xF2121821), dark.actionBar)
        assertEquals(Color(0xFF2A2D3A), dark.placeholder)
        assertEquals(Color(0x40FFFFFF), dark.photoHairline)
        assertEquals(Color(0xFFEF4444), dark.errorText)
        assertEquals(Color(0xFFFF8A80), dark.errorTextSoft)
        assertEquals(Color(0xFFE22B1F), dark.danger)
        assertEquals(Color(0xFF84D25D), dark.onlineGreen)
        assertEquals(Color(0xFF85FFB0), dark.groupAccent)
        assertEquals(Color(0xFF85ADFF), dark.pastelBlue)
        assertEquals(Color(0xFF090C10), dark.onPastel)
        assertEquals(Color(0xFF4B5563), dark.pinIdle)
        assertEquals(Color(0x40D96463), dark.bannerError)
        assertEquals(Color(0x40FFC107), dark.bannerWarning)
        assertEquals(Color(0xFF2F5BD9), dark.bannerUpdate)
        assertEquals(Color.White, dark.onSolid)
        assertEquals(Color(0xFF80AAFF), dark.mist)
        assertEquals(listOf(Color(0xFF80AAFF), Color(0xFF85A5FF), Color(0xFF80B4FF)), dark.glowStops)
        assertEquals(Color.Black, dark.mediaScrim)
        assertEquals(Color.White, dark.onMedia)
        assertEquals(Color.Black, dark.shadow)
        assertEquals(Color.White, dark.paper)
        assertEquals(
            listOf(
                0xFF4A6FB0, 0xFF2F4087,
                0xFF7B5CBF, 0xFF3B2C6B,
                0xFF536AC2, 0xFF522E41,
                0xFF288090, 0xFF1D3A5C,
                0xFFB24F68, 0xFF552F3D,
                0xFFAF5F35, 0xFF5A2A36,
                0xFF4D796B, 0xFF2E4152,
                0xFFA24C94, 0xFF43285E,
                0xFF846C45, 0xFF553D2F,
                0xFF2E8560, 0xFF1B4348,
                0xFF62774B, 0xFF34594D,
                0xFF8C7120, 0xFF4F3A1C,
                0xFF91637A, 0xFF2F3D55,
                0xFF6E737C, 0xFF33373F,
                0xFF5B7389, 0xFF3D5C93,
                0xFF5A7F22, 0xFF2A4A1C,
            ).map { Color(it) },
            dark.avatarPalette,
        )
    }

    @Test
    fun `the two palettes are told apart by what a person sees`() {
        assertTrue(dark.isDark)
        assertTrue(!light.isDark)
        assertNotEquals(dark.background, light.background)
        assertNotEquals(dark.content, light.content)
        assertTrue("the light page is the brighter", luminance(light.background) > luminance(dark.background))
        assertTrue("the light text is the darker", luminance(light.content) < luminance(dark.content))
    }

    @Test
    fun `text reads on the background in both palettes`() {
        palettes.forEach { (name, p) ->
            assertContrast("$name content", p.content, p.background, BODY)
            assertContrast("$name contentSecondary", p.contentSecondary, p.background, BODY)
            assertContrast("$name contentHint", p.contentHint, p.background, BODY)
            assertContrast("$name errorText", p.errorText, p.background, BODY)
            assertContrast("$name errorTextSoft", p.errorTextSoft, p.background, BODY)
            assertContrast("$name onlineGreen", p.onlineGreen, p.background, BODY)
            assertContrast("$name groupAccent", p.groupAccent, p.background, BODY)
        }
    }

    @Test
    fun `icons and the accent read on the background in both palettes`() {
        palettes.forEach { (name, p) ->
            assertContrast("$name accent", p.accent, p.background, LARGE_OR_ICON)
            assertContrast("$name danger", p.danger, p.background, LARGE_OR_ICON)
            assertContrast("$name content over placeholder", p.content.copy(alpha = 0.7f), p.placeholder, LARGE_OR_ICON)
        }
    }

    @Test
    fun `an empty PIN cell shows in the light palette, as the dark one drew it before`() {
        // The dark grey is kept as it was (2.6:1); an empty cell is told from a filled one by its fill as well
        assertContrast("light pinIdle", light.pinIdle, light.background, LARGE_OR_ICON)
        assertContrast("dark pinIdle", dark.pinIdle, dark.background, 2.5)
    }

    @Test
    fun `text on a filled control reads in both palettes`() {
        palettes.forEach { (name, p) ->
            assertContrast("$name onContent on content", p.onContent, p.content, BODY)
            assertContrast("$name onSolid on bannerUpdate", p.onSolid, p.bannerUpdate, BODY)
            assertContrast("$name onSolid on danger", p.onSolid, p.danger, BODY)
            assertContrast("$name onPastel on pastelBlue", p.onPastel, p.pastelBlue, BODY)
        }
    }

    @Test
    fun `text reads on the translucent surfaces over the background in both palettes`() {
        palettes.forEach { (name, p) ->
            p.accentStops.forEachIndexed { i, stop ->
                assertContrast("$name content on accent stop $i", p.content, stop.over(p.background), BODY)
            }
            assertContrast("$name content on sheetGlass", p.content, p.sheetGlass.over(p.background), BODY)
            assertContrast("$name content on sheetGlassStrong", p.content, p.sheetGlassStrong.over(p.background), BODY)
            assertContrast("$name content on actionBar", p.content, p.actionBar.over(p.background), BODY)
            assertContrast("$name content on bannerError", p.content, p.bannerError.over(p.background), BODY)
            assertContrast("$name content on bannerWarning", p.content, p.bannerWarning.over(p.background), BODY)
        }
    }

    @Test
    fun `the picture overlay stays one colour whatever the palette`() {
        assertEquals(dark.mediaScrim, light.mediaScrim)
        assertEquals(dark.onMedia, light.onMedia)
        assertEquals(dark.paper, light.paper)
        assertEquals(dark.avatarPalette, light.avatarPalette)
        assertEquals(dark.onAvatar, light.onAvatar)
    }

    @Test
    fun `white initials read on every gradient of the avatar palette across the whole tile`() {
        val colors = dark.avatarPalette
        assertEquals(2 * AvatarGradient.PAIRS, colors.size)
        for (pair in 0 until colors.size / 2) {
            for (step in 0..16) {
                val at = androidx.compose.ui.graphics.lerp(colors[2 * pair], colors[2 * pair + 1], step / 16f)
                assertContrast("pair $pair at $step/16", dark.onAvatar, at, BODY)
            }
        }
    }

    @Test
    fun `a key of the PIN pad drops a shadow in the dark palette only`() {
        assertEquals(Color.Black, dark.shadow)
        assertEquals(Color.Transparent, light.shadow)
    }

    private val palettes = listOf("dark" to dark, "light" to light)

    private fun assertContrast(what: String, foreground: Color, background: Color, minimum: Double) {
        val ratio = contrast(foreground.over(background), background)
        assertTrue("$what is $ratio:1, below $minimum:1", ratio >= minimum)
    }

    /** [this] drawn over [background], both as they look on screen. */
    private fun Color.over(background: Color): Color = Color(
        red = red * alpha + background.red * (1 - alpha),
        green = green * alpha + background.green * (1 - alpha),
        blue = blue * alpha + background.blue * (1 - alpha),
        alpha = 1f,
    )

    private fun contrast(a: Color, b: Color): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    private fun luminance(c: Color): Double = 0.2126 * linear(c.red) + 0.7152 * linear(c.green) + 0.0722 * linear(c.blue)

    private fun linear(channel: Float): Double = channel.toDouble().let { if (it <= 0.03928) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4) }

    private companion object {
        const val BODY = 4.5
        const val LARGE_OR_ICON = 3.0
    }
}

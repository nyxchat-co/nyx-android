package com.nyx.nyxchat.ui.theme

import org.jetbrains.skia.Data
import org.jetbrains.skia.FontMgr
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class InterDesktopFontTest {

    private val font = checkNotNull(FontMgr.default.makeFromData(Data.makeFromBytes(checkNotNull(javaClass.getResourceAsStream("/font/inter_desktop.ttf")).readBytes())))

    @Test
    fun `the heart, the sun and the warning sign are left to the system's emoji font`() {
        listOf(0x2764, 0x2600, 0x26A0).forEach { assertEquals(0, font.getUTF32Glyph(it).toInt()) }
    }

    @Test
    fun `letters and arrows are still drawn by Inter`() {
        listOf('a'.code, 'ž'.code, 'ж'.code, 0x2192).forEach { assertNotEquals(0, font.getUTF32Glyph(it).toInt()) }
    }
}

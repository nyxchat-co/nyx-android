package com.nyx.nyxchat.ui.icons

import androidx.compose.ui.graphics.vector.PathParser
import org.junit.Assert.assertTrue
import org.junit.Test

class NyxIconsTest {

    @Test
    fun `the filled Whistles bell parses, fill and strokes alike`() {
        val glyph = NyxIcons.BellSchoolFilled

        assertTrue(glyph.pathData.isNotEmpty())
        assertTrue(glyph.strokePathData.isNotEmpty())
        (glyph.pathData + glyph.strokePathData).forEach { data ->
            assertTrue(data, PathParser().parsePathString(data).toNodes().isNotEmpty())
        }
    }
}

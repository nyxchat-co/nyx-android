package com.nyx.nyxchat.ui.chat.components

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaFitTest {

    private val maxWidth = 280.dp
    private val maxHeight = 360.dp

    @Test
    fun `a text bubble leaves the opposite gutter on a phone and stops at the cap on a tablet`() {
        assertEquals(240f, textBubbleMaxWidth(288.dp).value, 0.01f)
        assertEquals(312f, textBubbleMaxWidth(360.dp).value, 0.01f)
        assertEquals(480f, textBubbleMaxWidth(1000.dp).value, 0.01f)
    }

    @Test
    fun `a landscape picture takes the full width and the height its shape gives`() {
        val size = fitMediaSize(aspectRatio = 2f, maxWidth = maxWidth, maxHeight = maxHeight)
        assertEquals(280f, size.width.value, 0.01f)
        assertEquals(140f, size.height.value, 0.01f)
    }

    @Test
    fun `a square picture is a square of the full width`() {
        val size = fitMediaSize(aspectRatio = 1f, maxWidth = maxWidth, maxHeight = maxHeight)
        assertEquals(280f, size.width.value, 0.01f)
        assertEquals(280f, size.height.value, 0.01f)
    }

    @Test
    fun `a tall picture stops at the height cap and gets narrower, keeping its shape`() {
        val size = fitMediaSize(aspectRatio = 0.5f, maxWidth = maxWidth, maxHeight = maxHeight)
        assertEquals(360f, size.height.value, 0.01f)
        assertEquals(180f, size.width.value, 0.01f)
    }

    @Test
    fun `a picture just under the height cap keeps the full width`() {
        // 280 / 0.78 = 358.97
        val size = fitMediaSize(aspectRatio = 0.78f, maxWidth = maxWidth, maxHeight = maxHeight)
        assertEquals(280f, size.width.value, 0.01f)
        assertEquals(280f / 0.78f, size.height.value, 0.01f)
    }

    @Test
    fun `extreme ratios stay inside both caps and keep their ratio`() {
        for (ratio in listOf(0.01f, 0.1f, 5f, 40f)) {
            val size = fitMediaSize(aspectRatio = ratio, maxWidth = maxWidth, maxHeight = maxHeight)
            assertTrue("width $ratio", size.width <= maxWidth)
            assertTrue("height $ratio", size.height <= maxHeight)
            assertEquals("ratio $ratio", ratio, size.width.value / size.height.value, ratio * 0.001f)
        }
    }

    @Test
    fun `a missing or unusable ratio falls back to the default landscape shape`() {
        val expected = fitMediaSize(AttachmentBubbleDefaults.DEFAULT_ASPECT_RATIO, maxWidth, maxHeight)
        assertEquals(210f, expected.height.value, 0.01f)
        for (ratio in listOf(null, 0f, -1f, Float.NaN, Float.POSITIVE_INFINITY)) {
            assertEquals("ratio $ratio", expected, fitMediaSize(ratio, maxWidth, maxHeight))
        }
    }
}

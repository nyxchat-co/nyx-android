package com.nyx.nyxchat.ui.mediaeditor

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The crop tool's maths (`docs/protocols/attachments.md`): where a corner may go, what a turn does to the rectangle, and which pixels it cuts. */
class CropMathTest {

    private val image = CropRect(0f, 0f, 400f, 300f)
    private val inner = CropRect(100f, 80f, 300f, 220f)

    private fun drag(rect: CropRect, corner: CropCorner, dx: Float, dy: Float) = CropMath.drag(rect, corner, dx, dy, 400, 300, minSide = 50f)

    @Test
    fun `should move only the edges of the dragged corner, within the picture and the minimum side`() {
        val cases = listOf(
            // corner, dx, dy, expected
            Triple(CropCorner.TOP_LEFT, 20f to 10f, CropRect(120f, 90f, 300f, 220f)),
            Triple(CropCorner.BOTTOM_RIGHT, -30f to -20f, CropRect(100f, 80f, 270f, 200f)),
            Triple(CropCorner.TOP_RIGHT, 500f to -500f, CropRect(100f, 0f, 400f, 220f)),
            Triple(CropCorner.BOTTOM_LEFT, -500f to 500f, CropRect(0f, 80f, 300f, 300f)),
            // past the opposite edge: stops a minimum side short of it
            Triple(CropCorner.TOP_LEFT, 500f to 500f, CropRect(250f, 170f, 300f, 220f)),
            Triple(CropCorner.BOTTOM_RIGHT, -500f to -500f, CropRect(100f, 80f, 150f, 130f)),
        )
        cases.forEach { (corner, move, expected) ->
            assertEquals("$corner by $move", expected, drag(inner, corner, move.first, move.second))
        }
    }

    @Test
    fun `should not ask for a minimum side larger than the picture`() {
        val small = CropMath.drag(CropRect(0f, 0f, 30f, 20f), CropCorner.BOTTOM_RIGHT, -100f, -100f, 30, 20, minSide = 50f)

        assertEquals(CropRect(0f, 0f, 20f, 20f), small)
    }

    @Test
    fun `should turn a rectangle with its picture a quarter clockwise`() {
        // A 400 x 300 picture becomes 300 x 400: its top left corner goes to the top right
        assertEquals(CropRect(0f, 0f, 300f, 400f), CropMath.rotateClockwise(image, imageHeight = 300))
        assertEquals(CropRect(80f, 100f, 220f, 300f), CropMath.rotateClockwise(inner, imageHeight = 300))
        // four turns bring it back
        var turned = inner
        var height = 300
        var width = 400
        repeat(4) {
            turned = CropMath.rotateClockwise(turned, height)
            height = width.also { width = height }
        }
        assertEquals(inner, turned)
    }

    @Test
    fun `should pick the nearest corner within reach, or none`() {
        assertEquals(CropCorner.TOP_LEFT, CropMath.cornerAt(inner, 110f, 90f, reach = 30f))
        assertEquals(CropCorner.BOTTOM_RIGHT, CropMath.cornerAt(inner, 290f, 210f, reach = 30f))
        assertEquals(CropCorner.TOP_RIGHT, CropMath.cornerAt(inner, 310f, 70f, reach = 30f))
        assertNull(CropMath.cornerAt(inner, 200f, 150f, reach = 30f))
    }

    @Test
    fun `should cut whole pixels inside the picture, at least one each way`() {
        assertArrayEquals(intArrayOf(100, 80, 200, 140), CropMath.toPixels(inner, 400, 300))
        assertArrayEquals(intArrayOf(10, 20, 31, 40), CropMath.toPixels(CropRect(10.4f, 19.6f, 40.6f, 60.2f), 400, 300))
        assertArrayEquals(intArrayOf(399, 299, 1, 1), CropMath.toPixels(CropRect(399.9f, 299.9f, 400f, 300f), 400, 300))
    }

    @Test
    fun `should fit a picture into the space and centre it`() {
        val wide = CropMath.fit(400, 300, boxWidth = 800f, boxHeight = 900f)
        assertEquals(ImageFit(2f, 0f, 150f), wide)
        val tall = CropMath.fit(300, 400, boxWidth = 900f, boxHeight = 800f)
        assertEquals(ImageFit(2f, 150f, 0f), tall)
    }
}

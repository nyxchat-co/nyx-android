package com.nyx.nyxchat.ui.call

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import org.junit.Assert.assertEquals
import org.junit.Test

class ZoomTest {
    private val box = Size(400f, 200f)

    @Test
    fun `pinching in never goes below the whole picture`() {
        val zoom = Zoom().transformed(Offset.Zero, Offset.Zero, 0.5f, box)

        assertEquals(Zoom(), zoom)
    }

    @Test
    fun `pinching out stops at the largest scale`() {
        val zoom = Zoom().transformed(Offset.Zero, Offset.Zero, 100f, box)

        assertEquals(MAX_ZOOM, zoom.scale)
    }

    @Test
    fun `zooming about the centre keeps the picture centred`() {
        val zoom = Zoom().transformed(Offset.Zero, Offset.Zero, 2f, box)

        assertEquals(Zoom(2f, Offset.Zero), zoom)
    }

    @Test
    fun `the point under the fingers stays under them`() {
        // A point 100 right of the centre, pinched to twice the size, must still be 100 right of the centre
        val focus = Offset(100f, 0f)

        val zoom = Zoom().transformed(focus, Offset.Zero, 2f, box)

        assertEquals(focus.x, zoom.offset.x + zoom.scale * focus.x, 0.001f)
    }

    @Test
    fun `a drag cannot take the picture's edge past the box`() {
        val zoomed = Zoom().transformed(Offset.Zero, Offset.Zero, 2f, box)

        val dragged = zoomed.transformed(Offset.Zero, Offset(10_000f, -10_000f), 1f, box)

        assertEquals(Offset(200f, -100f), dragged.offset)
    }

    @Test
    fun `a picture at its own size does not move`() {
        val dragged = Zoom().transformed(Offset.Zero, Offset(50f, 50f), 1f, box)

        assertEquals(Zoom(), dragged)
    }
}

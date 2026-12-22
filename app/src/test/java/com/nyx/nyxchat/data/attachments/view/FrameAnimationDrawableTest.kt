package com.nyx.nyxchat.data.attachments.view

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.Drawable
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.data.attachments.decode.ImageFormat
import com.nyx.nyxchat.data.attachments.media.AnimationFrame
import com.nyx.nyxchat.data.attachments.media.FrameBlend
import com.nyx.nyxchat.data.attachments.media.FrameDispose
import com.nyx.nyxchat.data.attachments.media.SplitAnimation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * [FrameCompositor]: what a canvas holds after frames with each disposal and blend
 * (`docs/protocols/attachments.md`, "On the device"), and [FrameAnimationDrawable]: the order the frames are asked for,
 * the time they show, and what a late or a failed one leaves on the canvas. The decoder is a stand-in; no
 * codec runs.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FrameAnimationDrawableTest {

    private val red = Color.rgb(255, 0, 0)
    private val green = Color.rgb(0, 255, 0)
    private val blue = Color.rgb(0, 0, 255)

    private fun frame(
        x: Int = 0,
        y: Int = 0,
        width: Int = 4,
        height: Int = 4,
        dispose: FrameDispose = FrameDispose.KEEP,
        blend: FrameBlend = FrameBlend.SOURCE,
        delay: Int = 100,
        id: Int = 0,
    ) = AnimationFrame(x, y, width, height, delay, dispose, blend, ImageFormat.PNG, byteArrayOf(id.toByte()))

    private fun solid(width: Int, height: Int, color: Int) = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }

    private fun FrameCompositor.pixel(x: Int, y: Int) = bitmap.getPixel(x, y)

    private fun assertNear(message: String, expected: Int, actual: Int) {
        listOf(Color::alpha, Color::red, Color::green, Color::blue).forEach { channel ->
            assertTrue("$message: expected ${Integer.toHexString(expected)}, was ${Integer.toHexString(actual)}", kotlin.math.abs(channel(expected) - channel(actual)) <= 2)
        }
    }

    // the compositor

    @Test
    fun `should leave a frame in place when it is kept and draw the next one beside it`() {
        val canvas = FrameCompositor(4, 4)

        canvas.apply(frame(0, 0, 2, 2, FrameDispose.KEEP), solid(2, 2, red))
        canvas.apply(frame(2, 2, 2, 2), solid(2, 2, green))

        assertEquals(red, canvas.pixel(0, 0))
        assertEquals(green, canvas.pixel(3, 3))
        assertEquals("outside both frames", Color.TRANSPARENT, canvas.pixel(3, 0))
    }

    @Test
    fun `should clear the rectangle of a frame that is disposed to the background`() {
        val canvas = FrameCompositor(4, 4)

        canvas.apply(frame(0, 0, 4, 4, FrameDispose.KEEP), solid(4, 4, blue))
        canvas.apply(frame(0, 0, 2, 2, FrameDispose.BACKGROUND), solid(2, 2, red))
        canvas.apply(frame(3, 3, 1, 1), solid(1, 1, green))

        assertEquals("cleared by the disposal, not painted over", Color.TRANSPARENT, canvas.pixel(0, 0))
        assertEquals("outside the disposed rectangle", blue, canvas.pixel(2, 2))
        assertEquals(green, canvas.pixel(3, 3))
    }

    @Test
    fun `should restore what a frame covered when it is disposed to the previous`() {
        val canvas = FrameCompositor(4, 4)

        canvas.apply(frame(0, 0, 4, 4), solid(4, 4, blue))
        canvas.apply(frame(1, 1, 2, 2, FrameDispose.PREVIOUS), solid(2, 2, red))
        assertEquals(red, canvas.pixel(1, 1))
        canvas.apply(frame(0, 0, 1, 1), solid(1, 1, green))

        assertEquals("the rectangle holds what it held before the frame", blue, canvas.pixel(1, 1))
        assertEquals(blue, canvas.pixel(2, 2))
        assertEquals(green, canvas.pixel(0, 0))
    }

    @Test
    fun `should composite a half-transparent frame over the canvas or replace it`() {
        val half = solid(2, 2, Color.argb(128, 0, 0, 255))
        val over = FrameCompositor(2, 2).apply {
            apply(frame(0, 0, 2, 2), solid(2, 2, red))
            apply(frame(0, 0, 2, 2, blend = FrameBlend.OVER), half)
        }
        val source = FrameCompositor(2, 2).apply {
            apply(frame(0, 0, 2, 2), solid(2, 2, red))
            apply(frame(0, 0, 2, 2, blend = FrameBlend.SOURCE), half)
        }

        assertNear("over", Color.argb(255, 127, 0, 128), over.pixel(0, 0))
        assertNear("source", Color.argb(128, 0, 0, 255), source.pixel(0, 0))
    }

    @Test
    fun `should drop everything a loop left when it starts over`() {
        val canvas = FrameCompositor(4, 4)
        canvas.apply(frame(0, 0, 4, 4, FrameDispose.PREVIOUS), solid(4, 4, red))

        canvas.reset()
        canvas.apply(frame(0, 0, 1, 1), solid(1, 1, green))

        assertEquals(green, canvas.pixel(0, 0))
        assertEquals(Color.TRANSPARENT, canvas.pixel(3, 3))
    }

    // the drawable

    /** The view system's side of the drawable: it keeps the one runnable the drawable asked for, and when. */
    private class Scheduler(var time: Long = 0) : Drawable.Callback {
        var task: Runnable? = null
        var at = 0L
        var invalidations = 0

        override fun invalidateDrawable(who: Drawable) {
            invalidations++
        }

        override fun scheduleDrawable(who: Drawable, what: Runnable, `when`: Long) {
            task = what
            at = `when`
        }

        override fun unscheduleDrawable(who: Drawable, what: Runnable) {
            if (task === what) task = null
        }

        /** Moves to when the drawable asked to run, and runs it. */
        fun fire() {
            time = maxOf(time, at)
            task!!.run()
        }
    }

    private inner class Player(
        plays: Int,
        val frames: List<AnimationFrame>,
        val colours: List<Int>,
        val decodes: MutableList<Int> = mutableListOf(),
        val gates: MutableMap<Int, CompletableDeferred<Bitmap?>> = mutableMapOf(),
        val failing: Set<Int> = emptySet(),
        var usable: Boolean = true,
    ) {
        val scheduler = Scheduler()
        val drawable: FrameAnimationDrawable

        init {
            val animation = SplitAnimation(4, 4, plays, frames)
            drawable = FrameAnimationDrawable(
                animation,
                solid(4, 4, colours[0]),
                decode = { frame ->
                    val index = frame.still[0].toInt()
                    decodes += index
                    when {
                        index in failing -> null
                        index in gates -> gates.getValue(index).await()
                        else -> solid(frame.width, frame.height, colours[index])
                    }
                },
                dispatcher = Dispatchers.Unconfined,
                usable = { usable },
                now = { scheduler.time },
            ).also {
                it.callback = scheduler
                it.setBounds(0, 0, 4, 4)
            }
        }

        fun shownColour(): Int = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).also { drawable.draw(Canvas(it)) }.getPixel(0, 0)
    }

    private fun player(plays: Int, vararg colours: Int, delay: Int = 100, configure: (Player) -> Unit = {}): Player = Player(
        plays,
        colours.indices.map { frame(id = it, delay = delay) },
        colours.toList(),
    ).also(configure)

    @Test
    fun `should show the frames in turn, asking for two ahead, and stop on the last after its plays`() {
        val player = player(2, red, green, blue)

        player.drawable.start()
        assertEquals("two ahead of the first", listOf(1, 2), player.decodes)
        assertEquals(red, player.shownColour())
        assertEquals(100L, player.scheduler.at)

        val seen = mutableListOf<Int>()
        while (player.drawable.isRunning) {
            player.scheduler.fire()
            seen += player.shownColour()
        }

        assertEquals("the last frame shows for its delay, then the animation ends", listOf(green, blue, red, green, blue, blue), seen)
        assertEquals("every frame of both plays asked for once, in order", listOf(1, 2, 0, 1, 2), player.decodes)
        assertEquals("the last frame stays", blue, player.shownColour())
        assertEquals(600L, player.scheduler.time)
    }

    @Test
    fun `should loop for ever when the plays are zero`() {
        val player = player(0, red, green)

        player.drawable.start()
        repeat(7) { player.scheduler.fire() }

        assertTrue(player.drawable.isRunning)
        assertEquals(green, player.shownColour())
    }

    @Test
    fun `should hold the current frame while the next is late and go on when it comes`() {
        val gate = CompletableDeferred<Bitmap?>()
        val player = player(0, red, green, blue) { it.gates[1] = gate }

        player.drawable.start()
        player.scheduler.fire()

        assertEquals("frame 1 is not decoded yet", red, player.shownColour())
        gate.complete(solid(4, 4, green))
        player.scheduler.time = 700
        player.scheduler.fire()
        assertEquals(green, player.shownColour())
        assertEquals("a late frame starts the delays over from now: the next is due 100 ms after it", 800L, player.scheduler.at)
    }

    @Test
    fun `should keep the last good frame when one fails and show the one after`() {
        val colours = listOf(red, green, blue)
        val player = Player(1, colours.indices.map { frame(id = it) }, colours, failing = setOf(1))

        player.drawable.start()
        player.scheduler.fire()
        assertEquals("frame 1 failed", red, player.shownColour())
        assertTrue(player.drawable.isRunning)

        player.scheduler.fire()
        assertEquals(blue, player.shownColour())
    }

    @Test
    fun `should stop on the last good frame when frames keep failing one after the other`() {
        val colours = listOf(red) + List(12) { green }
        val player = Player(0, colours.indices.map { frame(id = it) }, colours, failing = (1..12).toSet())

        player.drawable.start()
        var fires = 0
        while (player.drawable.isRunning && fires < 50) {
            player.scheduler.fire()
            fires++
        }

        assertFalse(player.drawable.isRunning)
        assertEquals(red, player.shownColour())
    }

    @Test
    fun `should go on from the frame it stopped on`() {
        val player = player(0, red, green, blue)
        player.drawable.start()
        player.scheduler.fire()

        player.drawable.stop()
        assertFalse(player.drawable.isRunning)
        assertNull("nothing is left scheduled", player.scheduler.task)
        player.drawable.start()
        player.scheduler.fire()

        assertEquals(blue, player.shownColour())
    }

    @Test
    fun `should stop for good and ask for nothing more once the session is not usable`() {
        val player = player(0, red, green)
        player.drawable.start()
        val asked = player.decodes.size

        player.usable = false
        player.scheduler.fire()

        assertFalse(player.drawable.isRunning)
        assertEquals(asked, player.decodes.size)
        assertEquals("frame stills are zeroed", 0, player.frames.sumOf { it.still.sumOf { b -> b.toInt() and 0xFF } })
        player.drawable.start()
        assertFalse(player.drawable.isRunning)
    }

    @Test
    fun `should not play a single frame and should size itself as its canvas`() {
        val player = player(0, red)

        player.drawable.start()

        assertFalse(player.drawable.isRunning)
        assertEquals(4 to 4, player.drawable.intrinsicWidth to player.drawable.intrinsicHeight)
    }
}

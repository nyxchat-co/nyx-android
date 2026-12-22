package com.nyx.nyxchat.data.attachments.media

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.data.attachments.crypto.MediaSniffer
import com.nyx.nyxchat.data.attachments.decode.ImageFormat
import com.nyx.nyxchat.data.attachments.media.TestAnimations.BLUE
import com.nyx.nyxchat.data.attachments.media.TestAnimations.GREEN
import com.nyx.nyxchat.data.attachments.media.TestAnimations.RED
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.nio.ByteBuffer
import java.util.zip.CRC32

/**
 * [AnimationFrames] (`docs/protocols/attachments.md`, "On the device"): a sanitized GIF, WebP or APNG
 * comes apart into standalone one-frame stills with the geometry and timing of the frames. Each still is
 * also decoded by the platform's own decoder, to show that what the isolated process is handed is an image.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AnimationFramesTest {

    // Canvas 6 × 4. Frame 1 sits inside it, frame 2 is the last and leaves by its background.
    private val shapes = listOf(
        TestFrame(0, 0, 6, 4, RED, delay = 0),
        TestFrame(2, 0, 3, 2, GREEN, delay = 5, dispose = 2),
        TestFrame(2, 2, 2, 2, BLUE, delay = 20, dispose = 1, over = false),
    )

    private fun decode(still: ByteArray): Bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(still)))

    private fun assertStills(split: SplitAnimation, format: ImageFormat, colours: List<Int>) {
        split.frames.forEachIndexed { index, frame ->
            val bitmap = decode(frame.still)
            assertEquals("frame $index format", format, frame.format)
            assertEquals("frame $index size", frame.width to frame.height, bitmap.width to bitmap.height)
            assertEquals("frame $index colour", colours[index], bitmap.getPixel(frame.width / 2, frame.height / 2))
            assertEquals("frame $index is a still of its own type", format.sniffedType, MediaSniffer.sniff(frame.still))
        }
    }

    @Test
    fun `should split a three-frame GIF into stills with delays, geometry and the loop count`() {
        val gif = TestAnimations.gif(6, 4, repeats = 2, frames = shapes)

        val split = AnimationFrames.split(gif)!!

        assertEquals(6 to 4, split.width to split.height)
        assertEquals("two repeats after the first play", 3, split.plays)
        assertEquals(listOf(0 to 0, 2 to 0, 2 to 2), split.frames.map { it.x to it.y })
        assertEquals(listOf(6 to 4, 3 to 2, 2 to 2), split.frames.map { it.width to it.height })
        // 0 and 5 hundredths: the first is clamped, the second is 50 ms
        assertEquals(listOf(100, 50, 200), split.frames.map { it.delayMillis })
        assertEquals(listOf(FrameDispose.KEEP, FrameDispose.PREVIOUS, FrameDispose.BACKGROUND), split.frames.map { it.dispose })
        assertStills(split, ImageFormat.GIF, listOf(RED, GREEN, BLUE))
    }

    @Test
    fun `should play a GIF without a loop extension once and one with a count of zero for ever`() {
        assertEquals(1, AnimationFrames.split(TestAnimations.gif(6, 4, repeats = null, frames = shapes))!!.plays)
        assertEquals(0, AnimationFrames.split(TestAnimations.gif(6, 4, repeats = 0, frames = shapes))!!.plays)
    }

    @Test
    fun `should play a GIF frame of 10 ms or less for 100 ms`() {
        // Hundredths of a second 0, 1 and 2 give 0, 10 and 20 ms; the first two are the ones a decoder stretches
        listOf(0 to 100, 1 to 100, 2 to 20, 10 to 100).forEach { (hundredths, expected) ->
            assertEquals("$hundredths cs", expected, AnimationFrames.gifDelayMillis(hundredths))
        }
        val gif = TestAnimations.gif(2, 2, repeats = 0, frames = listOf(0, 1, 2).map { TestFrame(0, 0, 2, 2, RED, delay = it) })
        assertEquals(listOf(100, 100, 20), AnimationFrames.split(gif)!!.frames.map { it.delayMillis })
    }

    @Test
    fun `should split a three-frame WebP into stills`() {
        val webp = TestAnimations.webp(
            6,
            4,
            loops = 4,
            frames = listOf(
                TestFrame(0, 0, 6, 4, RED, delay = 0),
                TestFrame(2, 0, 3, 2, GREEN, delay = 5, dispose = 1),
                TestFrame(2, 2, 2, 2, BLUE, delay = 20, dispose = 1, over = false),
            ),
        )

        val split = AnimationFrames.split(webp)!!

        assertEquals(6 to 4, split.width to split.height)
        assertEquals(4, split.plays)
        assertEquals(listOf(0 to 0, 2 to 0, 2 to 2), split.frames.map { it.x to it.y })
        assertEquals(listOf(6 to 4, 3 to 2, 2 to 2), split.frames.map { it.width to it.height })
        assertEquals("a millisecond duration of 0 or 5 plays for 100 ms", listOf(100, 100, 20), split.frames.map { it.delayMillis })
        assertEquals(listOf(FrameDispose.KEEP, FrameDispose.BACKGROUND, FrameDispose.BACKGROUND), split.frames.map { it.dispose })
        assertEquals(listOf(FrameBlend.OVER, FrameBlend.OVER, FrameBlend.SOURCE), split.frames.map { it.blend })
        assertStills(split, ImageFormat.WEBP, listOf(RED, GREEN, BLUE))
    }

    @Test
    fun `should split a three-frame APNG into PNG stills with the fdAT turned into IDAT`() {
        val apng = TestAnimations.apng(
            6,
            4,
            plays = 3,
            frames = listOf(
                TestFrame(0, 0, 6, 4, RED, delay = 1, apngDenominator = 10),
                TestFrame(2, 0, 3, 2, GREEN, delay = 5, dispose = 2),
                TestFrame(2, 2, 2, 2, BLUE, delay = 3, dispose = 1, over = false, apngDenominator = 0),
            ),
        )

        val split = AnimationFrames.split(apng)!!

        assertEquals(6 to 4, split.width to split.height)
        assertEquals(3, split.plays)
        assertEquals(listOf(0 to 0, 2 to 0, 2 to 2), split.frames.map { it.x to it.y })
        assertEquals(listOf(6 to 4, 3 to 2, 2 to 2), split.frames.map { it.width to it.height })
        // 1/10 s, 5/100 s and 3 over a denominator of 0, which is 100
        assertEquals(listOf(100, 50, 30), split.frames.map { it.delayMillis })
        assertEquals(listOf(FrameDispose.KEEP, FrameDispose.PREVIOUS, FrameDispose.BACKGROUND), split.frames.map { it.dispose })
        assertEquals(listOf(FrameBlend.OVER, FrameBlend.OVER, FrameBlend.SOURCE), split.frames.map { it.blend })
        assertStills(split, ImageFormat.PNG, listOf(RED, GREEN, BLUE))
        split.frames.forEach { assertChunksHaveTheirCrc(it.still) }
        split.frames.forEach { assertFalse(String(it.still, Charsets.ISO_8859_1).let { text -> "fdAT" in text || "fcTL" in text || "acTL" in text }) }
    }

    @Test
    fun `should leave out the image of an APNG that is not part of the animation`() {
        val apng = TestAnimations.apng(6, 4, plays = 0, hiddenDefault = true, frames = shapes.take(2).map { TestFrame(it.x, it.y, it.width, it.height, it.color, 1) })

        val split = AnimationFrames.split(apng)!!

        assertEquals(2, split.frames.size)
        assertEquals(0, split.plays)
        assertStills(split, ImageFormat.PNG, listOf(RED, GREEN))
    }

    @Test
    fun `should refuse bytes that break off or put a frame outside the canvas`() {
        val gif = TestAnimations.gif(6, 4, repeats = 0, frames = shapes)
        val outside = TestAnimations.gif(4, 4, repeats = 0, frames = shapes)
        assertNull("no trailer", AnimationFrames.split(gif.copyOf(gif.size - 1)))
        assertNull("a frame past the canvas", AnimationFrames.split(outside))
        assertNull("cut short", AnimationFrames.split(gif.copyOf(40)))
        assertNull("not an image", AnimationFrames.split(ByteArray(64)))
        val apng = TestAnimations.apng(6, 4, plays = 0, frames = shapes.map { TestFrame(it.x, it.y, it.width, it.height, it.color, 1) })
        assertNull("an APNG with no IEND", AnimationFrames.split(apng.copyOf(apng.size - 12)))
        assertNotNull(AnimationFrames.split(apng))
    }

    private fun assertChunksHaveTheirCrc(png: ByteArray) {
        var position = 8
        var seen = 0
        while (position < png.size) {
            val length = ByteBuffer.wrap(png, position, 4).int
            val crc = CRC32().apply { update(png, position + 4, 4 + length) }.value.toInt()
            assertEquals("CRC of the chunk at $position", crc, ByteBuffer.wrap(png, position + 8 + length, 4).int)
            position += 12 + length
            seen++
        }
        assertEquals(position, png.size)
        assertEquals("IHDR, IDAT, IEND", 3, seen)
    }
}

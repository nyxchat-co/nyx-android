package com.nyx.nyxchat.domain.attachment.editor

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/**
 * The blur brush of the media editor (`docs/protocols/attachments.md`) is destructive: what it covers keeps no
 * detail, whatever is done to the picture after, and what it does not cover is not touched.
 */
class PixelBlurTest {

    private val side = 96
    private val block = 12

    /** Noise on every channel: any detail left in a region shows as variance. */
    private fun noise(): IntArray = Random(7).let { random -> IntArray(side * side) { (0xFF shl 24) or random.nextInt(0x1000000) } }

    private fun variance(values: List<Int>): Double {
        val mean = values.average()
        return values.sumOf { (it - mean) * (it - mean) } / values.size
    }

    private fun IntArray.channel(x: Int, y: Int, shift: Int): Int = (this[y * side + x] shr shift) and 0xFF

    @Test
    fun `should leave no detail inside a cell the brush covers`() {
        // Given - noise, and the cells the brush's own rule gives
        val pixels = noise()
        val before = pixels.copyOf()
        val cell = PixelBlur.blockFor(side, side, radius = 30)

        // When
        PixelBlur.pixelate(pixels, 0, 0, side, side, centerX = 48, centerY = 48, radius = 30, block = cell)

        // Then - the pixels of the disc that share a cell are one colour, where the noise had variance
        val disc = (0 until side).flatMap { y -> (0 until side).filter { x -> inDisc(x, y, 30) }.map { x -> x to y } }
        disc.groupBy { (x, y) -> (y / cell) to (x / cell) }.values.forEach { inCell ->
            assertEquals(1, inCell.map { (x, y) -> pixels[y * side + x] }.toSet().size)
            if (inCell.size >= 20) assertTrue(variance(inCell.map { (x, y) -> before.channel(x, y, 8) }) > 1000.0)
        }
        // ...and the disc as a whole has far less variance than the noise had
        assertTrue(variance(disc.map { (x, y) -> pixels.channel(x, y, 8) }) < variance(disc.map { (x, y) -> before.channel(x, y, 8) }) / 5)
    }

    private fun inDisc(x: Int, y: Int, radius: Int) = (x - 48) * (x - 48) + (y - 48) * (y - 48) <= radius * radius

    @Test
    fun `should not touch a pixel outside the brush`() {
        val pixels = noise()
        val before = pixels.copyOf()

        PixelBlur.pixelate(pixels, 0, 0, side, side, centerX = 48, centerY = 48, radius = 18, block = block)

        for (y in 0 until side) {
            for (x in 0 until side) {
                if ((x - 48) * (x - 48) + (y - 48) * (y - 48) > 18 * 18) assertEquals(before[y * side + x], pixels[y * side + x])
            }
        }
    }

    @Test
    fun `should set each cell to the average of what it held`() {
        // Given - a cell that is half black and half white
        val pixels = IntArray(side * side) { (0xFF shl 24) }
        for (y in 0 until block) for (x in 0 until block / 2) pixels[y * side + x] = 0xFFFFFFFF.toInt()

        PixelBlur.pixelate(pixels, 0, 0, side, side, centerX = 6, centerY = 6, radius = 20, block = block)

        assertEquals(127, pixels.channel(3, 3, 0))
        assertArrayEquals(intArrayOf(127, 127), intArrayOf(pixels.channel(0, 0, 16), pixels.channel(11, 11, 8)))
    }

    @Test
    fun `should size the cells by the brush radius or the long edge, at least 12 px`() {
        assertEquals(12, PixelBlur.blockFor(300, 200, radius = 5))
        assertEquals(85, PixelBlur.blockFor(1536, 2048, radius = 40))
        assertEquals(98, PixelBlur.blockFor(1536, 2048, radius = 98))
        assertEquals(128, PixelBlur.blockFor(1536, 3072, radius = 20))
    }
}

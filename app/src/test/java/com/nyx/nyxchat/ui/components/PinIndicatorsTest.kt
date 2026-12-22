package com.nyx.nyxchat.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The PIN row is announced as "PIN, N of 6 digits entered". [enteredPinDigitCount] is the N, and
 * it is the only part of that sentence that can be wrong, so it is the part worth pinning down.
 */
class PinIndicatorsTest {

    @Test
    fun `should count the entered digits, clamped to the indicator count`() {
        assertEquals(0, enteredPinDigitCount(""))
        assertEquals(3, enteredPinDigitCount("123"))
        assertEquals(PIN_INDICATOR_COUNT, enteredPinDigitCount("123456"))
        // A keypress landing in the same frame as validation can briefly leave a 7th character in
        // the draft. Announcing "7 of 6 digits entered" would be nonsense.
        assertEquals(PIN_INDICATOR_COUNT, enteredPinDigitCount("1234567"))
        assertEquals(4, enteredPinDigitCount("123456", indicatorCount = 4))
    }

    @Test
    fun `should never repeat the star of the slot before`() {
        repeat(200) {
            val stars = arrayOfNulls<PinStar>(PIN_INDICATOR_COUNT)
            assignPinStars(stars, PIN_INDICATOR_COUNT)
            stars.toList().zipWithNext().forEach { (a, b) -> assertNotEquals(a, b) }
        }
    }

    @Test
    fun `should keep the star of a slot while its digit stays`() {
        val stars = arrayOfNulls<PinStar>(PIN_INDICATOR_COUNT)
        assignPinStars(stars, 2)
        val first = stars.toList()
        assignPinStars(stars, 2)
        assignPinStars(stars, 4)
        assertEquals(first.take(2), stars.toList().take(2))
        assertNull(stars[4])
    }

    @Test
    fun `should forget the star of a deleted slot and draw again on retype`() {
        val stars = arrayOfNulls<PinStar>(PIN_INDICATOR_COUNT)
        assignPinStars(stars, 3)
        assignPinStars(stars, 2)
        assertNull(stars[2])
        val seen = (0 until 200).map {
            assignPinStars(stars, 2)
            assignPinStars(stars, 3)
            stars[2]
        }.toSet()
        assertTrue(seen.size > 1)
    }

    @Test
    fun `should draw every star from the random source and not from the digit`() {
        val seen = (0 until 500).map { nextPinStar(null) }.toSet()
        assertEquals(PinStar.entries.toSet(), seen)
    }

    @Test
    fun `every star reaches the same outer radius and fits the cell`() {
        PinStar.entries.forEach { star ->
            val radii = starOutlines.getValue(star).radii
            assertEquals(STAR_OUTER_RADIUS, radii.max(), 1e-4f)
            assertTrue(radii.all { it > asteriskRadii.max() && it <= 15f })
        }
    }

    @Test
    fun `should be static when animations are turned off`() {
        assertTrue(isMotionReduced(0f))
        assertFalse(isMotionReduced(1f))
        assertFalse(isMotionReduced(0.5f))
    }

    @Test
    fun `the asterisk reaches 7_5 at its arm ends and 4 at its valleys`() {
        assertEquals(7.5f, asteriskRadii.max(), 0.05f)
        assertEquals(4f, asteriskRadii.min(), 0.05f)
        assertTrue(asteriskRadii.all { it > 0f })
    }

    @Test
    fun `after the append animation only the filled asterisk is drawn`() {
        PinStar.entries.forEach { star ->
            val layers = appendLayers(starOutlines.getValue(star), 350f)
            assertEquals(1, layers.size)
            assertTrue(layers.single().contentEquals(asteriskRadii))
        }
    }
}

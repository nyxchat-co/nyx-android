package com.nyx.nyxchat.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ButtonSizeTest {
    @Test
    fun `every size is the label line plus its padding and the ring on both sides`() {
        ButtonSize.entries.forEach { size ->
            val expected = size.textStyle.lineHeight.value +
                2 * size.verticalPadding.value +
                2 * Dimensions.buttonRingInset.value
            assertEquals(size.name, expected, size.height.value, 0f)
        }
    }

    @Test
    fun `heights never grow from Large to Chip`() {
        val heights = ButtonSize.entries.map { it.height.value }
        assertTrue(heights.zipWithNext().all { (taller, shorter) -> taller >= shorter })
    }

    @Test
    fun `Small is one touch target tall`() {
        assertEquals(Dimensions.minTouchTarget, ButtonSize.Small.height)
    }

    @Test
    fun `Chip is the chip pill plus the ring`() {
        assertEquals(Dimensions.chipHeight.value + 2 * Dimensions.buttonRingInset.value, ButtonSize.Chip.height.value, 0f)
    }
}

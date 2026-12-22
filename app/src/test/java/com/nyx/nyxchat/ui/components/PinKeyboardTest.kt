package com.nyx.nyxchat.ui.components

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.ui.theme.Dimensions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The keypad's key size and gap: the largest that fit, one for every key, never below the touch target. */
class PinKeyboardTest {

    private fun metrics(width: Dp, height: Dp) = pinKeypadMetrics(maxWidth = width, maxHeight = height)

    @Test
    fun `should use the full size when four rows and three columns fit`() {
        val m = metrics(width = 360.dp, height = 400.dp)

        assertEquals(Dimensions.pinKeyMaxSize, m.keySize)
        assertEquals(Dimensions.pinKeyGap, m.gap)
    }

    @Test
    fun `should use the full size when the height is unbounded`() {
        val m = metrics(width = 360.dp, height = Dp.Infinity)

        assertEquals(Dimensions.pinKeyMaxSize, m.keySize)
        assertEquals(Dimensions.pinKeyGap, m.gap)
    }

    @Test
    fun `should close the gaps first and keep the full key while it fits a short height`() {
        val m = metrics(width = 360.dp, height = 342.dp)

        assertEquals(Dimensions.pinKeyMaxSize, m.keySize)
        assertEquals(18.dp, m.gap)
    }

    @Test
    fun `should shrink the keys once the gaps are at their narrowest`() {
        val m = metrics(width = 360.dp, height = 300.dp)

        assertEquals(66.dp, m.keySize)
        assertEquals(PIN_KEY_MIN_GAP, m.gap)
    }

    @Test
    fun `should shrink to fit a narrow width`() {
        val width = 220.dp
        val m = metrics(width = width, height = 800.dp)

        assertEquals(width.value, (m.keySize * 3 + m.gap * 2).value, 0.01f)
    }

    @Test
    fun `should never go below the touch target`() {
        val m = metrics(width = 100.dp, height = 100.dp)

        assertEquals(Dimensions.minTouchTarget, m.keySize)
        assertTrue(m.gap > 0.dp)
    }
}

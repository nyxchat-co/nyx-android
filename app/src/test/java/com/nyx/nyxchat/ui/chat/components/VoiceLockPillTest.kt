package com.nyx.nyxchat.ui.chat.components

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceLockPillTest {

    @Test
    fun `should decelerate like the platform interpolator, from rest to arrival`() {
        assertEquals(0f, DecelerateEasing.transform(0f), 0f)
        assertEquals(0.75f, DecelerateEasing.transform(0.5f), 0.0001f)
        assertEquals(1f, DecelerateEasing.transform(1f), 0f)
    }

    @Test
    fun `should shorten the pill to a circle and fade its chevron along the drag`() {
        // progress, locked, expected height, expected chevron alpha, expected closed
        val rows = listOf(
            listOf(-1f, false, 112f, 1f, false),
            listOf(0f, false, 112f, 1f, false),
            listOf(0.25f, false, 94f, 0.5f, false),
            listOf(0.5f, false, 76f, 0f, false),
            listOf(1f, false, 40f, 0f, false),
            listOf(2f, false, 40f, 0f, false),
            listOf(1f, true, 40f, 0f, true),
        )
        for (row in rows) {
            val motion = lockPillMotion(row[0] as Float, row[1] as Boolean, 112.dp, 40.dp)
            assertEquals("height at ${row[0]}", row[2] as Float, motion.height.value, 0.001f)
            assertEquals("chevron at ${row[0]}", row[3] as Float, motion.chevronAlpha, 0.001f)
            assertEquals(row[4] as Boolean, motion.closed)
        }
        assertFalse(lockPillMotion(0.9f, false, 112.dp, 40.dp).closed)
        assertTrue(lockPillMotion(0f, true, 112.dp, 40.dp).closed)
    }
}

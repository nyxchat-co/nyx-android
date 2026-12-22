package com.nyx.nyxchat.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class NavPillTargetTest {
    @Test
    fun selectionDecidesPillScaleAndAlpha() {
        val cases = listOf(
            true to NavPillTarget(scale = 1f, alpha = 1f),
            false to NavPillTarget(scale = 0f, alpha = 0f),
        )
        for ((selected, expected) in cases) {
            assertEquals("selected=$selected", expected, navPillTarget(selected))
        }
    }

    @Test
    fun fillRevealRadiusGrowsFromCentreToHalfDiagonal() {
        val half = kotlin.math.sqrt(2f) * 12f
        val cases = listOf(0f to 0f, 0.5f to half / 2, 1f to half, -0.1f to 0f)
        for ((progress, radius) in cases) {
            assertEquals("progress=$progress", radius, fillRevealRadius(progress, 24f), 0.001f)
        }
    }
}

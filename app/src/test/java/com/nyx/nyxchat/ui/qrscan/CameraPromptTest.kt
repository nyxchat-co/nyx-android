package com.nyx.nyxchat.ui.qrscan

import org.junit.Assert.assertEquals
import org.junit.Test

class CameraPromptTest {
    @Test
    fun `the button follows the answer of the system dialog`() {
        val cases = listOf(
            Triple(false, false, false) to CameraPrompt.NONE,
            Triple(false, true, false) to CameraPrompt.NONE,
            Triple(true, true, false) to CameraPrompt.NONE,
            Triple(true, false, false) to CameraPrompt.ALLOW,
            Triple(true, false, true) to CameraPrompt.OPEN_SETTINGS,
        )
        cases.forEach { (input, expected) ->
            assertEquals(input.toString(), expected, cameraPrompt(input.first, input.second, input.third))
        }
    }

    @Test
    fun `the settings are offered only after a repeated launch was refused`() {
        val cases = listOf(
            // granted, rationale shown, launches
            Triple(true, false, 2) to false,
            Triple(false, true, 2) to false,
            Triple(false, false, 1) to false,
            Triple(false, false, 2) to true,
            Triple(false, false, 3) to true,
        )
        cases.forEach { (input, expected) ->
            assertEquals(input.toString(), expected, dialogBlocked(input.first, input.second, input.third))
        }
    }
}

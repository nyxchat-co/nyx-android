package com.nyx.nyxchat.ui.call

import com.nyx.nyxchat.domain.call.CallRoute
import com.nyx.nyxchat.ui.icons.NyxIcons
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class CallControlLookTest {

    @Test
    fun `should draw the outline glyph bare when a control is off and the solid glyph in the neutral circle when on`() {
        val cases = listOf(
            Triple(CallControl.MUTE to false, NyxIcons.Microphone, false),
            Triple(CallControl.MUTE to true, NyxIcons.MicrophoneOffFilled, true),
            Triple(CallControl.CAMERA to false, NyxIcons.Video, false),
            Triple(CallControl.CAMERA to true, NyxIcons.VideoFilled, true),
            Triple(CallControl.FLIP to false, NyxIcons.CameraRotate, false),
        )
        cases.forEach { (input, glyph, circled) ->
            val look = controlLook(input.first, input.second)

            assertSame("glyph of $input", glyph, look.glyph)
            assertEquals("circle of $input", circled, look.circled)
        }
    }

    @Test
    fun `should show the speaker for the earpiece and the active route as a glyph in the circle`() {
        val cases = listOf(
            null to (NyxIcons.Volume2 to false),
            CallRoute.EARPIECE to (NyxIcons.Volume2 to false),
            CallRoute.SPEAKER to (NyxIcons.Volume2Filled to true),
            CallRoute.BLUETOOTH to (NyxIcons.Bluetooth to true),
            CallRoute.WIRED to (NyxIcons.Headphones to true),
        )
        cases.forEach { (route, expected) ->
            val look = speakerLook(route)

            assertSame("glyph of $route", expected.first, look.glyph)
            assertEquals("circle of $route", expected.second, look.circled)
        }
    }
}

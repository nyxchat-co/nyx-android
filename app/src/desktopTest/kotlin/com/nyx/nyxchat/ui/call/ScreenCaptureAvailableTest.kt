package com.nyx.nyxchat.ui.call

import org.junit.Assert.assertEquals
import org.junit.Test

class ScreenCaptureAvailableTest {
    @Test
    fun `screen capture is hidden on a Wayland session of Linux and nowhere else`() {
        val table = listOf(
            Triple("Linux", "wayland", false),
            Triple("Linux", "Wayland", false),
            Triple("Linux", "x11", true),
            Triple("Linux", null, true),
            Triple("Mac OS X", "wayland", true),
            Triple("Windows 11", null, true),
        )
        table.forEach { (os, session, available) -> assertEquals("$os $session", available, screenCaptureAvailable(os, session)) }
    }
}

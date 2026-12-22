package com.nyx.nyxchat.desktop.window

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ShareExposureTest {
    @Test
    fun `a shared window never hides Nyx`() {
        assertFalse(ShareExposure.hidesWindow(screen = false, os = "Linux", windowExcluded = false))
        assertFalse(ShareExposure.hidesWindow(screen = false, os = "Mac OS X", windowExcluded = false))
    }

    @Test
    fun `Windows keeps the window while it is excluded from capture and hides it when the call was refused`() {
        assertFalse(ShareExposure.hidesWindow(screen = true, os = "Windows 11", windowExcluded = true))
        assertTrue(ShareExposure.hidesWindow(screen = true, os = "Windows 10", windowExcluded = false))
    }

    @Test
    fun `macOS hides the window for a whole screen on every version`() {
        assertTrue(ShareExposure.hidesWindow(screen = true, os = "Mac OS X", windowExcluded = true))
        assertTrue(ShareExposure.hidesWindow(screen = true, os = "Mac OS X", windowExcluded = false))
    }

    @Test
    fun `the sharing type keeps a window out of captures only before macOS 14`() {
        assertTrue(ShareExposure.honoursSharingType("10.16"))
        assertTrue(ShareExposure.honoursSharingType("12.7.4"))
        assertTrue(ShareExposure.honoursSharingType("13.6"))
        assertFalse(ShareExposure.honoursSharingType("14.5"))
        assertFalse(ShareExposure.honoursSharingType("15.1"))
        assertFalse(ShareExposure.honoursSharingType("unknown"))
    }

    @Test
    fun `Linux has no exclusion, so a whole screen hides the window`() {
        assertTrue(ShareExposure.hidesWindow(screen = true, os = "Linux", windowExcluded = false))
    }

    @Test
    fun `only macOS has a screen recording page to open`() {
        assertEquals(
            listOf("open", "x-apple.systempreferences:com.apple.preference.security?Privacy_ScreenCapture"),
            ShareExposure.permissionSettingsCommand("Mac OS X"),
        )
        assertNull(ShareExposure.permissionSettingsCommand("Windows 11"))
        assertNull(ShareExposure.permissionSettingsCommand("Linux"))
    }
}

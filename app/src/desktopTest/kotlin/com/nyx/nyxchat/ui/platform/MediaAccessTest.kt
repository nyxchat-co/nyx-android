package com.nyx.nyxchat.ui.platform

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MediaAccessTest {
    @Test
    fun `the authorization status of the system maps to what Nyx does next`() {
        val table = mapOf(
            0L to MediaAccess.NOT_DETERMINED,
            1L to MediaAccess.DENIED,
            2L to MediaAccess.DENIED,
            3L to MediaAccess.GRANTED,
            9L to MediaAccess.DENIED,
        )
        table.forEach { (status, access) -> assertEquals("status $status", access, mediaAccessOf(status)) }
    }

    @Test
    fun `a refusal leads to the privacy page of its device and notifications to none`() {
        assertEquals("x-apple.systempreferences:com.apple.preference.security?Privacy_Microphone", privacySettingsUri(AppPermission.Microphone))
        assertEquals("x-apple.systempreferences:com.apple.preference.security?Privacy_Camera", privacySettingsUri(AppPermission.Camera))
        assertNull(privacySettingsUri(AppPermission.Notifications))
    }
}

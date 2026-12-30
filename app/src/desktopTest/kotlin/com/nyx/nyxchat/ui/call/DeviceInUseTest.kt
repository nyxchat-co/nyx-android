package com.nyx.nyxchat.ui.call

import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceInUseTest {
    private val devices = listOf(MediaDevice("first", "First"), MediaDevice("second", "Second"))

    @Test
    fun `the first device is named unless Windows may start on another`() {
        listOf(
            Triple("Mac OS X", DeviceKind.MICROPHONE, "first"),
            Triple("Linux", DeviceKind.SPEAKER, "first"),
            Triple("Windows 11", DeviceKind.MICROPHONE, null),
            Triple("Windows 11", DeviceKind.SPEAKER, null),
            Triple("Windows 11", DeviceKind.CAMERA, "first"),
        ).forEach { (os, kind, used) -> assertEquals("$os $kind", used, deviceInUse(os, kind, null, devices)) }
        assertEquals("second", deviceInUse("Windows 11", DeviceKind.MICROPHONE, "second", devices))
    }
}

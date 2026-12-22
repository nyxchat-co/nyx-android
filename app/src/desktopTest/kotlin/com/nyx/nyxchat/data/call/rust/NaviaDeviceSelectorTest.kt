package com.nyx.nyxchat.data.call.rust

import com.nyx.nyxchat.ui.call.DeviceKind
import com.nyx.nyxchat.ui.call.MediaDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import uniffi.navia_call.CallException
import uniffi.navia_call.Device

class NaviaDeviceSelectorTest {
    private val chosen = mutableListOf<String>()
    private var refuse = false
    private val selector = NaviaDeviceSelector(
        list = { kind ->
            if (kind == DeviceKind.CAMERA) throw CallException.Camera("fixed") else listOf(Device("a", "Built-in ${kind.name.lowercase()}"), Device("b", "USB"))
        },
        choose = { kind, id ->
            if (refuse) throw CallException.AudioDevice("fixed")
            chosen += "$kind $id"
        },
    )

    @Test
    fun `the library's devices are listed by kind and a kind it cannot list has none`() {
        assertEquals(listOf(MediaDevice("a", "Built-in microphone"), MediaDevice("b", "USB")), selector.devices(DeviceKind.MICROPHONE))
        assertEquals(emptyList<MediaDevice>(), selector.devices(DeviceKind.CAMERA))
    }

    @Test
    fun `a choice is remembered once the library took it`() {
        selector.select(DeviceKind.SPEAKER, "b")
        refuse = true
        selector.select(DeviceKind.MICROPHONE, "a")

        assertEquals(listOf("SPEAKER b"), chosen)
        assertEquals("b", selector.selected(DeviceKind.SPEAKER))
        assertNull(selector.selected(DeviceKind.MICROPHONE))
    }
}

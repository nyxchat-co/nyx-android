package com.nyx.nyxchat.ui.call

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.components.BottomSheetModal
import com.nyx.nyxchat.ui.icons.NyxIcons

enum class DeviceKind { MICROPHONE, SPEAKER, CAMERA }

data class MediaDevice(val id: String, val name: String)

/** The microphones, speakers and cameras a call can use, and the one of each kind it uses now. */
interface CallDeviceSelector {
    fun devices(kind: DeviceKind): List<MediaDevice>

    /** The id the person chose, or null while the system default is in use. */
    fun selected(kind: DeviceKind): String?

    fun select(kind: DeviceKind, id: String)
}

/** The devices of the running app; the window provides them. */
val LocalCallDeviceSelector = staticCompositionLocalOf<CallDeviceSelector> { error("No call devices provided") }

/** The control that opens the device pickers on the call window. */
@Composable
internal fun CallDeviceMenu() {
    var open by remember { mutableStateOf(false) }
    ControlButton(ControlLook(NyxIcons.Settings, circled = open), stringResource(R.string.call_devices)) { open = true }
    if (open) {
        BottomSheetModal(title = stringResource(R.string.call_devices), onDismiss = { open = false }) {
            CallDevicePickers(LocalCallDeviceSelector.current, Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        }
    }
}

/** One row per kind of device; each opens the list of what is plugged in. */
@Composable
fun CallDevicePickers(selector: CallDeviceSelector, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        DevicePicker(stringResource(R.string.call_device_microphone), DeviceKind.MICROPHONE, selector)
        DevicePicker(stringResource(R.string.call_device_speaker), DeviceKind.SPEAKER, selector)
        DevicePicker(stringResource(R.string.call_device_camera), DeviceKind.CAMERA, selector)
    }
}

@Composable
private fun DevicePicker(label: String, kind: DeviceKind, selector: CallDeviceSelector) {
    var open by remember { mutableStateOf(false) }
    var chosen by remember { mutableStateOf(selector.selected(kind)) }
    var devices by remember { mutableStateOf(selector.devices(kind)) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, Modifier.padding(end = 12.dp))
        TextButton(onClick = {
            devices = selector.devices(kind)
            open = true
        }) {
            Text(devices.firstOrNull { it.id == chosen }?.name ?: label)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            devices.forEach { device ->
                DropdownMenuItem(
                    text = { Text(device.name) },
                    onClick = {
                        selector.select(kind, device.id)
                        chosen = device.id
                        open = false
                    },
                )
            }
        }
    }
}

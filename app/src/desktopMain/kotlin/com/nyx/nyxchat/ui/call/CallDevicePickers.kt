package com.nyx.nyxchat.ui.call

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.window.LocalWindowMenu
import com.nyx.nyxchat.ui.window.MenuAnchor
import com.nyx.nyxchat.ui.window.WindowMenuDivider
import com.nyx.nyxchat.ui.window.WindowMenuItem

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

/** The control that opens the window's menu of devices. */
@Composable
internal fun CallDeviceMenu() {
    val menu = LocalWindowMenu.current
    val selector = LocalCallDeviceSelector.current
    val label = stringResource(R.string.call_devices)
    var button by remember { mutableStateOf<LayoutCoordinates?>(null) }
    Box(Modifier.onGloballyPositioned { button = it }) {
        ControlButton(ControlLook(NyxIcons.Settings, circled = false), label) {
            button?.let { menu.show(label, MenuAnchor(it.boundsInRoot(), ButtonCorner), MenuWidth) { DeviceChoices(selector) } }
        }
    }
}

/**
 * The device of [kind] a call uses: the one chosen, else the system's first. On Windows WebRTC starts on the default communication
 * device, which need not be the first microphone or speaker listed, so none is named there until one was chosen.
 */
internal fun deviceInUse(os: String, kind: DeviceKind, chosen: String?, devices: List<MediaDevice>): String? = chosen ?: devices.firstOrNull()?.id?.takeUnless { os.startsWith("Windows") && kind != DeviceKind.CAMERA }

/** What is plugged in of each kind, with a mark on the one in use. */
@Composable
private fun DeviceChoices(selector: CallDeviceSelector) {
    val kinds = remember(selector) { DeviceKind.entries.map { it to selector.devices(it) } }
    kinds.forEachIndexed { index, (kind, devices) ->
        if (index > 0) WindowMenuDivider()
        Text(
            text = stringResource(kind.title),
            style = HeadingStyle,
            color = NyxTheme.colors.content.copy(alpha = HEADING_ALPHA),
            modifier = Modifier.padding(start = 10.dp, top = 8.dp, end = 10.dp, bottom = 4.dp).semantics { heading() },
        )
        val used = deviceInUse(System.getProperty("os.name"), kind, selector.selected(kind), devices)
        devices.forEach { device ->
            WindowMenuItem(NyxIcons.Check.takeIf { device.id == used }, device.name, { selector.select(kind, device.id) }, selected = device.id == used)
        }
    }
}

private val DeviceKind.title: Int
    get() = when (this) {
        DeviceKind.MICROPHONE -> R.string.call_device_microphone
        DeviceKind.SPEAKER -> R.string.call_device_speaker
        DeviceKind.CAMERA -> R.string.call_device_camera
    }

private val MenuWidth = 270.dp
private val ButtonCorner = 28.dp
private const val HEADING_ALPHA = 0.7f
private val HeadingStyle = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 18.sp)

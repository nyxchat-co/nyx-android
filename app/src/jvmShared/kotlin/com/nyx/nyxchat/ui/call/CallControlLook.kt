package com.nyx.nyxchat.ui.call

import com.nyx.nyxchat.domain.call.CallRoute
import com.nyx.nyxchat.ui.icons.NyxGlyph
import com.nyx.nyxchat.ui.icons.NyxIcons

internal enum class CallControl { MUTE, CAMERA, FLIP, SCREEN }

/** What an in-call control draws: its glyph, and a neutral circle behind it while it is on. */
internal class ControlLook(val glyph: NyxGlyph, val circled: Boolean)

internal fun controlLook(control: CallControl, on: Boolean): ControlLook = when (control) {
    CallControl.MUTE -> if (on) ControlLook(NyxIcons.MicrophoneOffFilled, true) else ControlLook(NyxIcons.Microphone, false)
    CallControl.CAMERA -> if (on) ControlLook(NyxIcons.VideoFilled, true) else ControlLook(NyxIcons.Video, false)
    CallControl.FLIP -> ControlLook(NyxIcons.CameraRotate, false)
    CallControl.SCREEN -> ControlLook(NyxIcons.ScreenShare, on)
}

/** The speaker control shows the route the audio takes; any route but the earpiece puts it in the circle. */
internal fun speakerLook(route: CallRoute?): ControlLook = when (route) {
    CallRoute.SPEAKER -> ControlLook(NyxIcons.Volume2Filled, true)
    CallRoute.BLUETOOTH -> ControlLook(NyxIcons.Bluetooth, true)
    CallRoute.WIRED -> ControlLook(NyxIcons.Headphones, true)
    CallRoute.EARPIECE, null -> ControlLook(NyxIcons.Volume2, false)
}

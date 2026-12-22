package com.nyx.nyxchat.data.call.rust

import com.nyx.nyxchat.ui.call.CallDeviceSelector
import com.nyx.nyxchat.ui.call.DeviceKind
import com.nyx.nyxchat.ui.call.MediaDevice
import uniffi.navia_call.CallException
import uniffi.navia_call.Device
import uniffi.navia_call.cameras
import uniffi.navia_call.microphones
import uniffi.navia_call.selectCamera
import uniffi.navia_call.selectMicrophone
import uniffi.navia_call.selectSpeaker
import uniffi.navia_call.speakers
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** The audio and video devices the navia call library lists. A kind it cannot list has no devices, and a choice it refuses is not remembered. */
@Singleton
class NaviaDeviceSelector internal constructor(
    private val list: (DeviceKind) -> List<Device>,
    private val choose: (DeviceKind, String) -> Unit,
) : CallDeviceSelector {
    @Inject
    constructor() : this(
        { kind ->
            when (kind) {
                DeviceKind.MICROPHONE -> microphones()
                DeviceKind.SPEAKER -> speakers()
                DeviceKind.CAMERA -> cameras()
            }
        },
        { kind, id ->
            when (kind) {
                DeviceKind.MICROPHONE -> selectMicrophone(id)
                DeviceKind.SPEAKER -> selectSpeaker(id)
                DeviceKind.CAMERA -> selectCamera(id)
            }
        },
    )

    private val chosen = ConcurrentHashMap<DeviceKind, String>()

    override fun devices(kind: DeviceKind): List<MediaDevice> = try {
        list(kind).map { MediaDevice(it.id, it.name) }
    } catch (e: CallException) {
        emptyList()
    }

    override fun selected(kind: DeviceKind): String? = chosen[kind]

    override fun select(kind: DeviceKind, id: String) {
        try {
            choose(kind, id)
            chosen[kind] = id
        } catch (e: CallException) {
            return
        }
    }
}

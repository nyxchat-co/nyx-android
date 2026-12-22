package com.nyx.nyxchat.data.devices

import com.nyx.nyxchat.data.ratchet.RatchetFrame
import javax.inject.Inject
import javax.inject.Singleton

/** Where an inbound ratchet frame files: the root it came from, the device DID it came through when that is not the root, and our roots it was addressed to. */
class Placement(val from: String, val via: String?, val to: List<String>) {
    override fun toString(): String = "Placement(device=${via != null})"
}

/** Places each inbound ratchet frame among the devices of its sender and of ours, before the frame is opened. */
@Singleton
class InboundDevices @Inject constructor(
    private val devices: DeviceDirectory,
    private val lists: dagger.Lazy<DeviceLists>,
) {

    /**
     * Where [frame] files, or null when its sender is a device a newer list dropped: that frame is dropped and never answered.
     * The list a linked device's pre-key message carries is applied first, when the message names the live spare, so the device is known under its root by the time the frame opens.
     */
    suspend fun place(frame: RatchetFrame): Placement? {
        if (devices.isRetired(frame.peerDid)) return null
        frame.devices?.let { lists.get().applyInBand(frame.ourDid, frame.peerDid, frame.ct, it) }
        val root = devices.rootOf(frame.peerDid)
        return Placement(root, frame.peerDid.takeIf { it != root }, frame.to.map { devices.rootOf(it) })
    }
}

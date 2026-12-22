package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.domain.control.WireResult
import com.nyx.nyxchat.domain.sync.SyncWire
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/** What runs when the connection comes up to deliver the `unlink` of removed devices that have not taken it yet. */
fun interface UnlinkRetry {
    suspend fun run()

    companion object {
        val None = UnlinkRetry { }
    }
}

/**
 * Keeps telling a removed device to leave until the mediator takes the `unlink` (protocol 7.6, "Removing a device"). The device is
 * gone from the account at once, but one that was offline would keep the account's data if the item died with its row. The pair
 * stays open until the item is taken; then it is retired.
 */
@Singleton
class OwedUnlinks @Inject constructor(
    private val devices: DeviceBook,
    private val transport: LinkTransport,
) : UnlinkRetry {

    private val lock = Mutex()

    override suspend fun run() = lock.withLock {
        for (device in devices.owedUnlinks()) {
            when (transport.send(SyncWire.TYPE, LinkItems.unlinkBody(), device.linkOurDid, device.linkPeerDid)) {
                WireResult.ACKED, WireResult.REFUSED -> {
                    devices.settleUnlink(device.id)
                    transport.retire(device.linkOurDid, device.linkPeerDid)
                }
                else -> Unit
            }
        }
    }
}

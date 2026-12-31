package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.domain.control.WireResult
import com.nyx.nyxchat.domain.sync.SyncWire
import com.nyx.nyxchat.domain.whistle.MailboxHold
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/** What runs when the connection comes up to deliver the `unlink` of removed devices that have not taken it yet. */
fun interface UnlinkRetry {
    /** With [up], a mailbox of ours whose link has just come up; with null, the main connection did. */
    suspend fun run(up: String?)

    companion object {
        val None = UnlinkRetry { }
    }
}

/**
 * Keeps telling a removed device to leave until the mediator takes the `unlink` (protocol 7.6, "Removing a device"). The device is
 * gone from the account at once, but one that was offline would keep the account's data if the item died with its row. The pair
 * stays open until the item is taken; then it is retired. A pair that is a mailbox at Maximum ([MailboxHold]) is told when that
 * pair's own link comes up, and only that pair then.
 */
@Singleton
class OwedUnlinks @Inject constructor(
    private val devices: DeviceBook,
    private val transport: LinkTransport,
    private val mailboxes: MailboxHold = MailboxHold.None,
) : UnlinkRetry {

    private val lock = Mutex()

    override suspend fun run(up: String?) = lock.withLock {
        val only = up?.takeIf { mailboxes.holds(it) }
        for (device in devices.owedUnlinks()) {
            if (if (only != null) device.linkOurDid != only else mailboxes.holds(device.linkOurDid)) continue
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

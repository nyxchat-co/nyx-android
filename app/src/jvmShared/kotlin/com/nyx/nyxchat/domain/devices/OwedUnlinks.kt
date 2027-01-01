package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.domain.control.WireResult
import com.nyx.nyxchat.domain.sync.SyncWire
import com.nyx.nyxchat.domain.whistle.MailboxHold
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/** What runs for the link pairs when the connection comes up: the other end of a pair that is over is told, and a link a dead process left is ended. */
fun interface UnlinkRetry {
    /** With [up], a mailbox of ours whose link has just come up; with null, the main connection did. */
    suspend fun run(up: String?)

    companion object {
        val None = UnlinkRetry { }
    }
}

/** Whether the pair of [device] may be written on when [up] has come up ([UnlinkRetry.run]): a mailbox only on its own link, any other pair only on the main connection. */
internal suspend fun MailboxHold.reaches(device: OwnDevice, up: String?): Boolean = if (holds(device.linkOurDid) || (up != null && holds(up))) device.linkOurDid == up else true

@Singleton
class LinkPairUpkeep @Inject constructor(
    private val owed: OwedUnlinks,
    private val link: LinkDeviceUseCase,
    private val closes: OwedCloses,
) : UnlinkRetry {
    override suspend fun run(up: String?) {
        owed.run(up)
        link.resume(up)
        closes.run(up)
    }
}

/**
 * Keeps telling a removed device to leave until the mediator takes the `unlink` (protocol 7.6, "Removing a device"). The device is
 * gone from the account at once, but one that was offline would keep the account's data if the item died with its row. In the same way
 * the main device is told `left` by a device whose join did not finish, which it would go on listing. The pair stays open until the item
 * is taken; then it is retired. A pair that is a mailbox at Maximum ([MailboxHold]) is told when that pair's own link comes up, and only
 * that pair then.
 */
@Singleton
class OwedUnlinks @Inject constructor(
    private val devices: DeviceBook,
    private val transport: LinkTransport,
    private val mailboxes: MailboxHold = MailboxHold.None,
) : UnlinkRetry {

    private val lock = Mutex()

    override suspend fun run(up: String?) = lock.withLock {
        for (device in devices.owedUnlinks()) {
            if (mailboxes.reaches(device, up)) send(device)
        }
    }

    /** Sends what is owed to [device] now, dialling a pair that is a mailbox, as the person just removed it. True when the mediator took it. */
    suspend fun tell(device: OwnDevice): Boolean = lock.withLock { send(device) == WireResult.ACKED }

    private suspend fun send(device: OwnDevice): WireResult {
        val result = transport.send(SyncWire.TYPE, if (device.main) LinkItems.leftBody() else LinkItems.unlinkBody(), device.linkOurDid, device.linkPeerDid)
        if (result == WireResult.ACKED || result == WireResult.REFUSED) {
            devices.settleUnlink(device)
            transport.retire(device.linkOurDid, device.linkPeerDid)
        }
        return result
    }
}

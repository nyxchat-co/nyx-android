package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import javax.inject.Inject

/**
 * Makes a DID of its own under each of our roots on a linked device, most recent chat first, and tells the main device
 * the DID, its identity key and the bundles the peers of the root start a session from (`sync device-keys`, protocol 7.7).
 * The mediator allows 500 new bindings a day, so one pass makes at most [MAX_PER_PASS]; a later pass goes on with the rest.
 */
class DeviceMinter @Inject constructor(
    private val roots: RootChats,
    private val transport: LinkTransport,
    private val devices: DeviceBook,
    private val outbox: SyncQueue,
    private val mode: MaxAnonymityMode,
) {

    /** How many of our roots a linked device has no DID of its own under yet; none on the main device. */
    suspend fun pending(): Int {
        if (devices.isMain()) return 0
        val done = devices.thisDeviceRoots()
        return roots.all().count { it.root !in done }
    }

    /** How many roots got a DID in this pass. */
    suspend fun mintAll(limit: Int = MAX_PER_PASS): Int {
        val done = devices.thisDeviceRoots()
        var count = 0
        for (chat in roots.all()) {
            if (chat.root in done) continue
            if (count >= limit) break
            val did = transport.mintDeviceDid(chat.conversationId) ?: continue
            val bundles = chat.peers.mapNotNull { peer -> transport.mintBundle(did)?.let { peer to it } }
            val ik = (bundles.firstOrNull()?.second ?: transport.mintBundle(did))?.ik ?: continue
            val parts = bundles.chunked(LinkItems.MAX_BUNDLES).ifEmpty { listOf(emptyList()) }
            // A DID kept without its report would be passed over by every later pass, and never reach the main device
            devices.putThisDevice(did, chat.root, ik) {
                for (part in parts) {
                    val items = part.map { (peer, bundle) -> DeviceKeyBundle(did, peer, bundle.otk, bundle.kem, bundle.caps) }
                    outbox.queueQuiet(LinkItems.deviceKeys(DeviceKeys(chat.root, did, ik, items)))
                }
            }
            // At Maximum the report waits for the link pair's own link: sent behind the mint, it would tie the new mailbox to the account
            if (!(mode.isLevelChosen && mode.isOn())) outbox.flush()
            count++
        }
        return count
    }

    companion object {
        const val MAX_PER_PASS = 400

        /** How many mailboxes a Maximum device makes in one go: ten in a burst would tie them together in time for the mediator. */
        const val CHATS_AT_MAXIMUM = 1
    }
}

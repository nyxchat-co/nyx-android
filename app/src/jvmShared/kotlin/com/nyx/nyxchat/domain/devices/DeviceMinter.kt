package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Makes a DID of its own under each of our roots on a linked device, most recent chat first, and tells the main device
 * the DID, its identity key and the bundles the peers of the root start a session from (`sync device-keys`, protocol 7.7).
 * The mediator allows 500 new bindings a day, so one pass makes at most [MAX_PER_PASS]; a later pass goes on with the rest.
 */
@Singleton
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

    private fun atMaximum() = mode.isLevelChosen && mode.isOn()

    private val pass = Mutex()

    /**
     * How many roots got a DID in this pass. One pass at a time: two would each make a DID for the same root. The level is read
     * before each DID: at Maximum a pass makes one, and a pass that began below it makes no more once the level is raised, or the
     * chats left would each get a mailbox, one right after another.
     */
    suspend fun mintAll(limit: Int = MAX_PER_PASS): Int = pass.withLock {
        val beganAtMaximum = atMaximum()
        val done = devices.thisDeviceRoots()
        var count = 0
        for (chat in inOrder(roots.all().filter { it.root !in done }, smallestFirst = done.isEmpty() && !beganAtMaximum)) {
            if (count >= limit || atMaximum() && (!beganAtMaximum || count > 0)) break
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
            if (!atMaximum()) outbox.flush()
            count++
        }
        count
    }

    /**
     * A group the account has left comes last: no list ever answers for it. With [smallestFirst] the chat with the fewest peers leads: the join
     * waits for the answer to the first report, and the main device writes to every peer of its chat before it takes anything else from this device.
     */
    private suspend fun inOrder(chats: List<RootChat>, smallestFirst: Boolean): List<RootChat> {
        val (listed, left) = chats.partition { roots.isListed(it.root) }
        val first = if (smallestFirst) listed.minByOrNull { it.peers.size } else null
        return listOfNotNull(first) + listed.filter { it !== first } + left
    }

    companion object {
        const val MAX_PER_PASS = 400

        /** How many mailboxes a Maximum device makes in one go: ten in a burst would tie them together in time for the mediator. */
        const val CHATS_AT_MAXIMUM = 1
    }
}

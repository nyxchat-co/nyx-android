package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.domain.model.PeerBundle
import com.nyx.nyxchat.domain.sync.SyncItem

/**
 * One other device of this account and the link pair that reaches it. [main] says this other device is the main one;
 * a single-device account has none.
 */
data class OwnDevice(
    val id: String,
    val name: String,
    val platform: String,
    val main: Boolean,
    val linkOurDid: String,
    val linkPeerDid: String,
) {
    override fun toString(): String = "OwnDevice(main=$main)"
}

/** What the linking of devices keeps about the account's devices, its link pairs and the lists this device holds for its own roots. */
interface DeviceBook {

    suspend fun ownDevices(): List<OwnDevice>

    suspend fun ownDeviceById(id: String): OwnDevice?

    suspend fun ownDeviceByPeerLink(linkPeerDid: String): OwnDevice?

    /** The device that showed a link code of ours and has not been answered by the main device yet. */
    suspend fun pendingJoinOn(linkOurDid: String): OwnDevice?

    suspend fun putOwnDevice(device: OwnDevice)

    suspend fun deleteOwnDevice(id: String)

    /** Names the pending device [id], which the new device answered; false when it is gone or already named, so a link that was undone meanwhile is not brought back. */
    suspend fun nameOwnDevice(id: String, name: String, platform: String): Boolean

    /** The pending device [id] said it gives the closings of its DIDs (protocol 7.6), so it needs no update to be cut off. */
    suspend fun noteGivesClosings(id: String)

    /** Whether [ownDeviceId] has a DID on a list we signed: it filed the account and is a device of it. */
    suspend fun isListed(ownDeviceId: String): Boolean

    /** Pairs that are over at this end and whose other device the mediator has not yet told: a removed device is owed an `unlink`, a main device this one left a `left`. */
    suspend fun owedUnlinks(): List<OwnDevice>

    /** Keeps [device] and its pair until it is told that the pair is over. */
    suspend fun oweUnlink(device: OwnDevice)

    /** [device] was told: the debt is paid. */
    suspend fun settleUnlink(device: OwnDevice)

    /** Settings are taken under any rev again: the revs of one main device say nothing of the next. */
    suspend fun forgetSettings()

    /** Whether this device is the account's main device: no other device of the account holds that role. */
    suspend fun isMain(): Boolean

    /** Whether a list of the main device names a DID of this device: the account counts it among its devices. */
    suspend fun isThisDeviceListed(): Boolean

    /** The roots this device has a DID of its own under. */
    suspend fun thisDeviceRoots(): Set<String>

    /** The DID this device speaks as under [root], or null when it has none. */
    suspend fun thisDeviceDid(root: String): String?

    /** Records the DID [did] this device made under [root], with its identity key, in one write with [report], which tells the main device of it. */
    suspend fun putThisDevice(did: String, root: String, ik: ByteArray?, report: suspend () -> Unit = {})

    /** Drops the DID [did] this device made and is not to use: it speaks as it no longer. */
    suspend fun dropThisDevice(did: String) = Unit

    /** The DID [did] this device just made is a mailbox: it writes nothing until its wait is over ([MailboxWaits]). */
    suspend fun holdNewMailbox(did: String) = Unit

    /** Drops the mark that [conversationId] is new to this device, once its DID is stored. */
    suspend fun forgetNew(conversationId: String) = Unit

    /** Whether the list the main device signed for [root] names the DID this device has there. */
    suspend fun isNamedHere(root: String): Boolean = false

    /**
     * Forgets this device's DID under [root] when the list held names it and the newer one of [version] with [blob] does not: the chat moved on
     * without it, and nothing takes it back. The DID forgotten, or null.
     */
    suspend fun forgetDroppedDid(root: String, version: Long, blob: ByteArray): String? = null

    /** Whether the main device of this linked one said it keeps the report for a chat it has not moved yet. */
    suspend fun mainHoldsUnmoved(): Boolean = false

    /** The mailboxes made here for a chat that no row of a device names. */
    suspend fun unnamedMailboxes(): List<String> = emptyList()

    /** Files the signed list [blob] of our own [root] at [version], with its `dl` [tag]. */
    suspend fun putOwnList(root: String, version: Long, tag: String, blob: ByteArray)
}

/** The items of linking, owed to the other devices of the account and sent over the link pairs. */
interface SyncQueue {

    /** [item], owed to every device that may take it. */
    suspend fun queue(item: SyncItem)

    /** [queue] without sending, for an item that is written together with more; it fails when the item cannot be kept. */
    suspend fun queueQuiet(item: SyncItem)

    /** The queued reports of [did] are what the person asked for: they keep no time from now on. False when none is queued. */
    suspend fun releaseReports(did: String): Boolean = false

    /** Sends what the person asked for over the link pair to the main device, which it may dial. */
    suspend fun sendAsked() = Unit

    /** Sends what is queued for the link pairs; at Maximum the items of a chat wait for a frame of their chat. */
    suspend fun flush()

    /** [items], in order, owed to the one device [ownDeviceId] only. False when they could not be kept: nothing is then owed, and nothing went. */
    suspend fun queueFor(ownDeviceId: String, items: List<SyncItem>): Boolean

    /**
     * [queueFor] for what the person just asked for (linking, unlinking, a request and its answer): at Maximum it may dial that device's link
     * pair. [onQueued] runs between the queue and the send, and not at all when the items cannot be kept.
     */
    suspend fun queueForPerson(ownDeviceId: String, items: List<SyncItem>, onQueued: () -> Unit = {}): Boolean

    /** Called before the snapshot of [ownDeviceId] is read: a chat made from then on, and what is said in any, goes to that device behind it. [queueForPerson] of the snapshot ends this. */
    suspend fun snapshotBegins(ownDeviceId: String)

    /** Whether every item owed to [ownDeviceId] has been taken by the mediator. */
    suspend fun nothingOwedTo(ownDeviceId: String): Boolean

    /** How many items are still owed to [ownDeviceId]. */
    suspend fun owedTo(ownDeviceId: String): Int
}

/**
 * One of our roots: our DID in a direct chat or a group, the chat it belongs to and the peer roots there. [isNew] is set on a linked device for
 * a chat it learned of after the link, or a group it learned was joined again; the chats the link brought are not new.
 */
class RootChat(val root: String, val conversationId: String, val peers: List<String>, val isNew: Boolean = false) {
    override fun toString() = "RootChat(peers=${peers.size})"
}

/** Our roots, as the chats name them, the most recently active first. */
fun interface RootChats {
    suspend fun all(): List<RootChat>

    /** Whether the main device signs lists for [root]: not for a group the account has left. */
    suspend fun isListed(root: String): Boolean = true
}

/** Takes a removed device out of the lists we sign. */
fun interface DeviceWithdrawal {

    /**
     * Signs the next version of the lists without the devices of [ownDeviceId]; the roots that changed. Nothing is sent from here,
     * so it may run inside [inOneWrite]: what our other devices are owed leaves with [sendWithdrawn]. Each peer is owed the
     * new list behind the next frame to it, and at once with [atOnce], which only the person chooses.
     */
    suspend fun withdraw(ownDeviceId: String, atOnce: Boolean): List<String>

    /** Runs [write] as one write of the database: all of what it stores is kept, or none of it. */
    suspend fun inOneWrite(write: suspend () -> Unit) = write()

    /** Sends what [withdraw] queued for our other devices. */
    suspend fun sendWithdrawn() = Unit
}

/** Starts the outbound session of a spare bundle a peer parked for one of our DIDs. */
fun interface SpareSessions {
    suspend fun start(ourDid: String, peerDid: String, bundle: PeerBundle)
}

/** The wait of a mailbox a linked device has just made before it writes anything (`docs/protocols/mailboxes.md`). */
interface MailboxWaits {

    /** The mailbox [did] was just made. */
    suspend fun made(did: String)

    /** A list of the main device names [did]: its wait starts, once. */
    suspend fun listed(did: String)

    object None : MailboxWaits {
        override suspend fun made(did: String) = Unit

        override suspend fun listed(did: String) = Unit
    }
}

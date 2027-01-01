package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import com.nyx.nyxchat.domain.whistle.MailboxDids
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Makes a DID of its own under each of our roots on a linked device, most recent chat first, and tells the main device
 * the DID, its identity key and the bundles the peers of the root start a session from (`sync device-keys`, protocol 7.7).
 * The mediator allows 500 new bindings a day, so one pass makes at most [MAX_PER_PASS]; a later pass goes on with the rest.
 *
 * At Maximum each DID is a mailbox, and mailboxes made in a burst, or one for every chat the account has, would tie the
 * chats of the account together for the mediator. There only a chat made after the link gets one ([RootChat.isNew]), one
 * a pass, on the schedule of the chat moves; the chats the link brought get none by themselves, only when the person asks ([ask]). A
 * device whose link pair is no mailbox makes none there at all ([MainPair]).
 *
 * Each DID is reported with its closing ([Closer]), without which the main device cannot cut it off.
 */
@Singleton
class DeviceMinter @Inject constructor(
    private val roots: RootChats,
    private val transport: LinkTransport,
    private val devices: DeviceBook,
    private val outbox: SyncQueue,
    private val mode: MaxAnonymityMode,
    private val closer: Closer,
    private val mainPair: dagger.Lazy<MainPair>? = null,
    private val mailboxes: dagger.Lazy<MailboxDids>? = null,
) {

    /** How many of our roots a linked device has no DID of its own under yet; none on the main device. */
    suspend fun pending(): Int {
        if (devices.isMain()) return 0
        return waiting(devices.thisDeviceRoots()).size
    }

    /** A level not chosen yet counts as Maximum: nothing is made in a burst before the person said which it is. */
    private fun atMaximum() = !mode.isLevelChosen || mode.isOn()

    /** The chats this device still makes a DID for, of those not in [done]. */
    private suspend fun waiting(done: Set<String>): List<RootChat> {
        val onlyNew = atMaximum()
        if (onlyNew && mainPair?.get()?.isMailbox() == false) return emptyList()
        return roots.all().filter { it.root !in done && (!onlyNew || it.isNew) }
    }

    private val pass = Mutex()

    /**
     * The person asked for [conversationId]: this device's DID there is made now where it has none, and reported anew where the main
     * device's list does not name it. A mailbox made here waits for nothing, and its report keeps no time. Only this chat's report is
     * released. [noted] runs once the DID stands and before anything is sent. False when there was no DID to be had.
     */
    suspend fun ask(conversationId: String, noted: suspend (did: String) -> Unit): Boolean {
        var isOwed = false
        val asked = pass.withLock {
            if (devices.isMain()) return@withLock null
            val chat = roots.all().firstOrNull { it.conversationId == conversationId } ?: return@withLock null
            val kept = devices.thisDeviceDid(chat.root)
            // At Maximum a DID that is no mailbox is not used again: one made below it would tie the chat's mailbox to the account
            val dropped = kept?.takeIf { atMaximum() && isNoMailbox(it) }
            if (dropped != null) devices.dropThisDevice(dropped)
            val did = kept?.takeIf { dropped == null } ?: transport.mintDeviceDid(conversationId) ?: return@withLock null
            isOwed = !devices.isNamedHere(chat.root)
            // One that was reported and has no answer is reported again
            if (isOwed && !outbox.releaseReports(did) && !report(chat, did, isAsked = true)) return@withLock null
            did
        } ?: return false
        noted(asked)
        if (isOwed) outbox.sendAsked()
        return true
    }

    private suspend fun isNoMailbox(did: String) = mailboxes?.get()?.isMailbox(did) == false

    /**
     * Keeps [did] as this device's under the root of [chat], in one write with the report that tells the main device of it, with the
     * bundles the peers there start a session from. False when no bundle could be made.
     */
    private suspend fun report(chat: RootChat, did: String, isAsked: Boolean): Boolean {
        // Made below Maximum and the level raised since: it is not reported there, and a later ask makes a mailbox
        if (atMaximum() && isNoMailbox(did)) return false
        val bundles = chat.peers.mapNotNull { peer -> transport.mintBundle(did)?.let { peer to it } }
        val ik = (bundles.firstOrNull()?.second ?: transport.mintBundle(did))?.ik ?: return false
        // A main device that cuts this one off lists no DID without its closing: one that was not signed is made again later
        val close = closer.sign(did) ?: return false
        val parts = bundles.chunked(LinkItems.MAX_BUNDLES).ifEmpty { listOf(emptyList()) }
        // A DID kept without its report would be passed over by every later pass, and never reach the main device
        // Asked of the DID itself: the level may have changed since it was made
        val isHeld = mailboxes?.get()?.isMailbox(did) == true
        devices.putThisDevice(did, chat.root, ik) {
            if (isHeld) devices.holdNewMailbox(did)
            for (part in parts) {
                val items = part.map { (peer, bundle) -> DeviceKeyBundle(did, peer, bundle.otk, bundle.kem, bundle.caps) }
                outbox.queueQuiet(LinkItems.deviceKeys(DeviceKeys(chat.root, did, ik, items, close, mailbox = isHeld)))
            }
            if (isAsked) outbox.releaseReports(did)
            devices.forgetNew(chat.conversationId)
        }
        return true
    }

    /**
     * Closes the mailboxes of this linked device that none of its rows names: one whose ask or pass was cut off after it was made, or one
     * dropped and not closed. Between two passes, so a mailbox being made is none of them.
     */
    suspend fun closeUnnamed() = pass.withLock {
        if (devices.isMain()) return@withLock
        devices.unnamedMailboxes().forEach { transport.discardDeviceDid(it) }
    }

    /**
     * How many roots got a DID in this pass. One pass at a time: two would each make a DID for the same root. The level is read
     * before each DID: at Maximum a pass makes one, and a pass that began below it makes no more once the level is raised, or the
     * chats left would each get a mailbox, one right after another.
     */
    suspend fun mintAll(limit: Int = MAX_PER_PASS): Int = pass.withLock {
        val beganAtMaximum = atMaximum()
        val done = devices.thisDeviceRoots()
        var count = 0
        val later = mutableListOf<String>()
        try {
            for (chat in inOrder(waiting(done), smallestFirst = done.isEmpty() && !beganAtMaximum)) {
                if (count >= limit || atMaximum() && (!beganAtMaximum || count > 0)) break
                val did = transport.mintDeviceDid(chat.conversationId) ?: continue
                if (!report(chat, did, isAsked = false)) continue
                if (mailboxes?.get()?.isMailbox(did) != true) {
                    if (done.size + count < CALLABLE_AT_ONCE) transport.deviceDidsKept(listOf(did)) else later += did
                }
                // At Maximum the report waits for the link pair's own link: sent behind the mint, it would tie the new mailbox to the account
                if (!atMaximum()) outbox.flush()
                count++
            }
        } finally {
            // A pass that stopped at its limit has chats left to mint for, and the mints come first: the next connect advertises these
            if (later.isNotEmpty() && count < limit) transport.deviceDidsKept(later)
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

        /**
         * How many DIDs are advertised as soon as they are kept, so their chats can be called while the rest are made. The mediator counts a
         * new DID and its call verifier alike against the 500 changes of an account's day, and a chat without a DID gets no messages.
         */
        const val CALLABLE_AT_ONCE = 40
    }
}

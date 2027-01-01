package com.nyx.nyxchat.data.devices

import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.DeviceDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.dao.HELD_KEYS_SCOPE
import com.nyx.nyxchat.data.local.database.dao.HELD_KEYS_SCOPE_END
import com.nyx.nyxchat.data.local.database.dao.MOVED_ROOT_SCOPE
import com.nyx.nyxchat.data.local.database.dao.MessageControlOutboxDao
import com.nyx.nyxchat.data.local.database.entity.ControlOutboxKind
import com.nyx.nyxchat.data.local.database.entity.DeviceEntity
import com.nyx.nyxchat.data.local.database.entity.DeviceListEntity
import com.nyx.nyxchat.data.local.database.entity.MessageControlOutboxEntity
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.data.local.database.entity.RemovalTelling
import com.nyx.nyxchat.data.local.database.entity.SyncRevEntity
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.ratchet.RatchetService
import com.nyx.nyxchat.data.sync.QueuedAtMove
import com.nyx.nyxchat.data.sync.SyncOutbox
import com.nyx.nyxchat.data.sync.SyncRoutes
import com.nyx.nyxchat.domain.devices.DeviceBundle
import com.nyx.nyxchat.domain.devices.DeviceFrames
import com.nyx.nyxchat.domain.devices.DeviceKeys
import com.nyx.nyxchat.domain.devices.DevicesFrame
import com.nyx.nyxchat.domain.devices.LinkItems
import com.nyx.nyxchat.domain.devices.ListSigner
import com.nyx.nyxchat.domain.devices.ListVersions
import com.nyx.nyxchat.domain.devices.OwnList
import com.nyx.nyxchat.domain.devices.OwnLists
import com.nyx.nyxchat.domain.devices.SpareHandOver
import com.nyx.nyxchat.domain.rebind.RebindLists
import com.nyx.nyxchat.domain.storage.StorageClock
import com.nyx.nyxchat.domain.sync.SyncItem
import com.nyx.nyxchat.domain.whistle.MailboxHold
import com.nyx.nyxchat.utils.isStoreFailure
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The main device's book of the lists it signs (protocol 7.6): for each of our roots, the linked devices of
 * the account and the signed list that names them. A linked device tells the main device the DID it minted
 * under a root ([takeKeys]); the main device signs the next version, owes each peer of that root the list as a
 * quiet `devices` row, and hands the linked devices their copy and the peers' spares ([OwnLists]). Removing a
 * device ([withdraw]) signs the next version without it and owes the peers that, quietly, the same way.
 *
 * A root that moves to a new DID with `did-rebind` gets a fresh list under the new root ([listFor]), and the devices follow it
 * once the chat has moved ([moved]). No device follows from a root that is no mailbox onto a mailbox: it has no DID in the chat
 * from then on.
 *
 * At Maximum a DID is named only under a root that is a mailbox: a report for any other is kept until the chat has moved, or the
 * level is lower ([takeHeld]).
 *
 * Only the main device calls this: it is the one device that holds the keys of the roots.
 */
@Singleton
class OwnDeviceLists internal constructor(
    private val dao: DeviceDao,
    private val roots: OwnRoots,
    private val signer: ListSigner,
    private val control: MessageControlOutboxDao,
    private val outbox: SyncOutbox,
    private val spares: SpareSource,
    private val usedLocally: suspend (String) -> Boolean,
    private val clock: () -> Long,
    private val ringTokens: suspend (ownDeviceId: String, ourRoot: String, peers: List<String>) -> Boolean = { _, _, _ -> true },
    private val devicesOf: suspend (peerRoot: String) -> List<String> = { listOf(it) },
    private val transaction: DatabaseTransactionRunner = InPlace,
    private val forgetDevice: suspend (deviceDid: String) -> Unit = {},
    private val isMailbox: suspend (did: String) -> Boolean = { false },
    private val closings: KeyClosings = KeyClosings.None,
    private val isMaximum: () -> Boolean = { false },
) : RebindLists {

    @Inject
    constructor(
        dao: DeviceDao,
        roots: OwnRoots,
        signer: ListSigner,
        control: MessageControlOutboxDao,
        outbox: SyncOutbox,
        directory: DeviceDirectory,
        ratchet: dagger.Lazy<RatchetService>,
        conversationDao: ConversationDao,
        groupMemberDao: GroupMemberDao,
        clock: StorageClock,
        rings: dagger.Lazy<RingTokens>,
        routes: SyncRoutes,
        transaction: DatabaseTransactionRunner,
        mailboxes: dagger.Lazy<MailboxHold>,
        closings: DeviceClosings,
    ) : this(
        dao,
        roots,
        signer,
        control,
        outbox,
        object : SpareSource {
            override suspend fun take(ourDid: String, peerDid: String): SpareHandOver? {
                val spare = directory.takeSpare(ourDid, peerDid) ?: return null
                val ik = ratchet.get().pinnedKey(ourDid, peerDid) ?: return null
                return SpareHandOver(ourDid, peerDid, ik, spare.otk, spare.kem, spare.caps)
            }
        },
        { did -> conversationDao.findAnyConversationCandidates(did).isNotEmpty() || groupMemberDao.findAllRowsByGroupDid(did).isNotEmpty() },
        clock::nowMillis,
        { ownDeviceId, ourRoot, peers -> rings.get().giveTo(ownDeviceId, ourRoot, directory.fanOut(peers).keys.toList()) },
        { peer -> directory.fanOut(listOf(peer)).keys.toList() },
        transaction,
        { deviceDid -> ratchet.get().forgetDevice(deviceDid) },
        { did -> mailboxes.get().isMailbox(did) },
        closings,
        { routes.perConversation() },
    )

    /** Where the spares of the peers come from, so the book is tested without a ratchet. */
    internal interface SpareSource {
        suspend fun take(ourDid: String, peerDid: String): SpareHandOver?
    }

    /**
     * Linked device [ownDeviceId] runs 1.0.3, and one linked earlier may have lost what it was told: it is queued the account's name and
     * level as they are, then once more the ring tokens of every chat it has a DID in, as when it reported that DID. A chat it has no
     * DID in gets them with the DID ([takeKeys]). All of it leaves behind a user frame or at a connect. The mark follows, so a try
     * that was cut short, or that storage failed, is made again.
     */
    suspend fun giveRingTokensAgain(ownDeviceId: String) {
        val mark = "$RINGS_AGAIN_SCOPE$ownDeviceId"
        if (dao.revOf(mark) != null) return
        val device = dao.ownDeviceById(ownDeviceId) ?: return
        // Ahead of the tokens, so that it is not behind one in the queue
        outbox.queueSettingsAgain(ownDeviceId)
        var all = true
        for (row in dao.devicesOfOwn(ownDeviceId)) {
            val chat = roots.of(row.rootDid) ?: continue
            if (!hears(device, chat.root)) continue
            if (!ringTokens(ownDeviceId, chat.root, chat.peers)) all = false
        }
        if (all) dao.putRev(SyncRevEntity(mark, 1))
    }

    /**
     * A move made the pairs of [ourRoot] and [peers] new, so the tokens a linked device holds ring nobody there: each one that has a
     * DID under [ourRoot] is queued the new ones. Only one heard to run 1.0.3 ([giveRingTokensAgain]): an older one may keep none and
     * loses what comes behind one, and is given all of them when it is heard. The move stands when this fails, and a device whose
     * tokens were not queued is given all of them when next heard.
     */
    suspend fun giveRingTokensOfMove(ourRoot: String, peers: List<String>) {
        try {
            val given = dao.linkedDevicesOf(ourRoot).mapNotNull { it.ownerDeviceId }.distinct().filter { id ->
                dao.revOf(RINGS_AGAIN_SCOPE + id) != null && dao.ownDeviceById(id)?.let { hears(it, ourRoot) } == true
            }
            // Each mark goes first and comes back once its tokens are queued, so that a try that failed or was cut short leaves none
            given.forEach { dao.dropRev(RINGS_AGAIN_SCOPE + it) }
            for (device in given) if (ringTokens(device, ourRoot, peers)) dao.putRev(SyncRevEntity(RINGS_AGAIN_SCOPE + device, 1))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "The ring tokens of a move were not queued (${e.javaClass.simpleName})")
        }
    }

    /**
     * Takes what linked device [device] reports of the DID it minted under [keys]`.root`: the DID is filed, the
     * list is signed anew, the peers named by the bundles are owed it, and the device gets its copy with the spares.
     * All but the bundles is one write: a DID that is filed is taken for one the device has its copy for.
     */
    suspend fun takeKeys(device: OwnDeviceEntity, keys: DeviceKeys) = takeKeys(device, keys, atOnce = true)

    /** Takes the reports that were kept and may be taken now; one whose chat or device is gone is dropped. */
    suspend fun takeHeld() {
        for (held in dao.revsBetween(HELD_KEYS_SCOPE, HELD_KEYS_SCOPE_END)) {
            val (root, ownDeviceId, item) = held.scope.removePrefix(HELD_KEYS_SCOPE).split('\n', limit = 3)
            val device = dao.ownDeviceById(ownDeviceId)
            val chat = chatOf(root)
            if (device != null && chat != null && waitsForItsMove(chat.root)) continue
            val keys = LinkItems.parseDeviceKeys(SyncItem.Other(LinkItems.DEVICE_KEYS, item))
            // Not sent at once: timed with a move, the answer would be tied to it
            if (device != null && keys != null) takeKeys(device, keys, atOnce = false)
            dao.dropRev(held.scope)
        }
    }

    private suspend fun waitsForItsMove(root: String) = isMaximum() && !isMailbox(root)

    private suspend fun hears(device: OwnDeviceEntity, root: String) = mayBeTold(device, root, isMaximum(), isMailbox)

    private suspend fun takeKeys(device: OwnDeviceEntity, keys: DeviceKeys, atOnce: Boolean) {
        val chat = chatOf(keys.root) ?: return Logger.d(TAG, "Device keys for a root that no chat has dropped")
        // Where the root is now: the device reports the one it holds, which this device may have moved since
        val root = chat.root
        // Only a mailbox waits: any other DID would be listed beside the chat's mailbox, so it is filed where the root is now, and stays behind
        if (keys.mailbox && waitsForItsMove(root)) {
            val item = LinkItems.deviceKeys(keys).json
            return dao.putRev(SyncRevEntity("$HELD_KEYS_SCOPE${keys.root}\n${device.id}\n$item", 1))
        }
        if (!hears(device, root)) return Logger.d(TAG, "Device keys refused: the root is a mailbox and the pair is none")
        val known = dao.getDevice(keys.did)
        var list = dao.getList(root)?.takeIf { it.own }
        if (known == null) {
            if (usedLocally(keys.did) || dao.linkedDevicesOf(root).size >= DeviceFrames.MAX_LINKED) return Logger.d(TAG, "Device keys refused: the DID is in use or the list is full")
        } else if (known.rootDid != root || known.ownerDeviceId != device.id) {
            return Logger.d(TAG, "Device keys refused: the DID belongs to another")
        }
        if (!closings.admits(device.id, keys)) return Logger.d(TAG, "Device keys refused: no closing for the DID")
        // The list names it: signed now for a DID filed here, and also for one an earlier run filed without signing
        val named = list?.let { DeviceListBlob.devicesOf(it.blob) }.orEmpty()
        if (known?.retiredAt == null && keys.did !in named) {
            list = transaction {
                if (known == null) dao.putDevice(DeviceEntity(keys.did, root, keys.ik, ownerDeviceId = device.id))
                closings.keep(device.id, root, keys)
                val signed = sign(root) ?: return@transaction null
                val handedOver = handOverSpares(chat)
                outbox.queueQuietFor(device.id, listOf(LinkItems.lists(OwnLists(listOf(OwnList(root, signed.blob)), handedOver))))
                // It can ring every device of every contact of the chat from now on
                ringTokens(device.id, root, chat.peers)
                signed
            } ?: return
            if (atOnce) outbox.flushLinking()
        } else {
            closings.keep(device.id, root, keys)
        }
        val blob = list?.blob ?: return
        // Quiet, so linking wakes no contact: a row goes behind the next frame to its peer, when a linked device asks for the chat
        // (`announce`), or behind a live message of that peer ([StaleListRelay])
        keys.bundles.filter { it.peer in chat.peers }.forEach { bundle ->
            owe(chat.conversationId, bundle.peer, DevicesFrame(blob, listOf(DeviceBundle(keys.did, bundle.otk, bundle.kem, bundle.caps))))
        }
    }

    /** The chat of our root [root], or of the root it moved to since, as [moved] noted it. */
    private suspend fun chatOf(root: String): OwnRootChat? {
        var at = root
        repeat(MAX_MOVES) {
            roots.of(at)?.let { return it }
            val from = "$MOVED_ROOT_SCOPE$at "
            at = dao.scopeBetween(from, "$MOVED_ROOT_SCOPE$at!")?.removePrefix(from) ?: return null
        }
        return roots.of(at)
    }

    /**
     * Signs the next version of the lists without the devices of [ownDeviceId], and owes each peer of those roots the new
     * list. Nothing is sent from here: the row goes behind the next frame to that peer, as at linking, or with [atOnce]
     * on the next pass of the outbox. The sessions with the device's DIDs are dropped and its rows retired, so no frame of it
     * is taken again. The roots that changed are returned.
     */
    suspend fun withdraw(ownDeviceId: String, atOnce: Boolean = false): List<String> {
        val telling = if (atOnce) RemovalTelling.AT_ONCE else RemovalTelling.QUIET
        // Retired rows too: a removal that ended part way left them out of the table's list but maybe not out of the signed one
        val gone = dao.everyDeviceOfOwn(ownDeviceId)
        val changed = ArrayList<String>()
        for (row in gone) {
            // One write: a frame of the device is opened before it, and what that stored goes here, or after it, and finds the row retired
            transaction {
                forgetDevice(row.deviceDid)
                dao.retireDevice(row.deviceDid, clock())
            }
            // A root with no chat is told to nobody, and its keys may be gone: it is not signed
            val chat = roots.of(row.rootDid) ?: continue
            val list = sign(row.rootDid) ?: continue
            changed += row.rootDid
            for (peer in chat.peers) owe(chat.conversationId, peer, DevicesFrame(list.blob, emptyList()), telling)
        }
        val remaining = dao.ownDevices().filter { it.id != ownDeviceId }
        for (device in remaining) {
            val lists = changed.filter { hears(device, it) }.mapNotNull { root -> dao.getList(root)?.takeIf { it.own }?.let { OwnList(root, it.blob) } }
            if (lists.isEmpty()) continue
            val items = listOf(LinkItems.lists(OwnLists(lists, emptyList())))
            outbox.queueQuietFor(device.id, items)
        }
        return changed
    }

    /** Sends what [withdraw] queued for our other devices. */
    suspend fun sendWithdrawn() {
        // At Maximum a send would write every other pair at once, and a removal is not always something the person just did
        if (!isMaximum()) outbox.flushLinking()
    }

    /**
     * The list that goes with the `did-rebind` from [old] to [new]. The new root has no list yet, so it starts at a version
     * of its own, which also keeps the old and the new root from being matched by number. Signed once and kept: every
     * repeat of the rebind carries the same bytes, until the devices it names are no longer the ones there are.
     */
    override suspend fun listFor(old: String, new: String): ByteArray? {
        val kept = dao.getList(new)?.takeIf { it.own }
        // Under [new] already: what a device has reported for it, or all of them once the chat has moved
        val linked = keys((if (staysBehind(old, new)) emptyList() else dao.linkedDevicesOf(old)) + dao.linkedDevicesOf(new))
        if (kept == null && linked.isEmpty()) return null
        if (kept != null) {
            if (names(kept, linked)) return kept.blob
            // The peer may have the one before, and takes no second rebind: [follow] owes it this one
            dao.putRev(SyncRevEntity(RESIGNED_SCOPE + new, 1))
        }
        return sign(new, linked)?.blob
    }

    /** Whether the linked devices of [old] stay behind at a move to [new]. */
    private suspend fun staysBehind(old: String, new: String) = isMailbox(new) && !isMailbox(old)

    override suspend fun moved(old: String, new: String) {
        val own = dao.ownDevices()
        val behind = staysBehind(old, new)
        val untold = own.filterNot { hears(it, new) }.map { it.id }.toSet()
        withContext(QueuedAtMove) {
            // The notice is owed by the write that moves them
            transaction {
                val lists = follow(old, new, behind, linked = own.any { !it.main })
                for (device in own) {
                    val told = if (device.id in untold) lists.filterNot { it.root == new } else lists
                    if (told.isNotEmpty()) outbox.queueQuietFor(device.id, listOf(LinkItems.lists(OwnLists(told, emptyList()))))
                }
            }
            // Behind the list in the queue
            if (own.any { !it.main }) roots.of(new)?.let { giveRingTokensOfMove(it.root, it.peers) }
        }
    }

    override suspend fun afterMoved() {
        // At Maximum it waits for its pair's own link: sent behind the move, it would be tied to it in time
        if (!isMaximum()) outbox.flushLinking()
        takeHeld()
    }

    /** Takes the devices and the list of [old] to [new], in one write; the lists the other devices of ours are to get. */
    private suspend fun follow(old: String, new: String, behind: Boolean, linked: Boolean): List<OwnList> {
        // Kept for a linked device that has no DID under [old] yet, and will report one for it
        if (linked) {
            val from = "$MOVED_ROOT_SCOPE$old "
            dao.dropScopesBetween(from, "$MOVED_ROOT_SCOPE$old!")
            dao.putRev(SyncRevEntity("$from$new", 1))
        }
        // The closings go where the device rows go; those of devices that stay behind keep the socket they have
        if (!behind) dao.moveClosings(old, new)
        val signed = dao.getList(new)?.takeIf { it.own }
        if (signed == null && dao.linkedDevicesOf(old).isEmpty()) return emptyList()
        var left: OwnList? = null
        if (behind) {
            val stayed = dao.linkedDevicesOf(old)
            // Retired where they are: a report that names one again is refused, and no list under [new] ever does
            stayed.forEach { dao.retireDevice(it.deviceDid, clock()) }
            if (stayed.isNotEmpty()) left = withoutDevices(old)
        } else {
            dao.moveDevices(old, new)
        }
        dao.deleteList(old)
        // A device reported between the list of this move and its answer is filed and not named yet; one removed since is still named
        val now = keys(dao.linkedDevicesOf(new))
        val resigned = takeResigned(new)
        val current = when {
            signed == null && now.isEmpty() -> null
            signed != null && names(signed, now) -> signed.also { if (resigned) owePeers(new, it.blob) }
            else -> sign(new)?.also { owePeers(new, it.blob) }
        }
        // A list of the new root that names none of our devices is nothing to them
        return listOfNotNull(left, (current ?: signed)?.blob?.takeIf { now.isNotEmpty() }?.let { OwnList(new, it) })
    }

    /**
     * The list of [root] naming none of our devices, which tells a linked device that its DID there is over; null where no list was signed
     * before, or the key to sign one is gone.
     */
    private suspend fun withoutDevices(root: String): OwnList? {
        if (dao.getList(root)?.own != true) return null
        return try {
            sign(root, emptyList())?.let { OwnList(root, it.blob) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e.isStoreFailure()) throw e
            Logger.w(TAG, "The list of a root left behind was not signed (${e.javaClass.simpleName})")
            null
        }
    }

    override suspend fun dropped(new: String) {
        dao.getList(new)?.takeIf { it.own }?.let { dao.deleteList(new) }
        takeResigned(new)
    }

    /** Whether the list of a move to [new] was signed a second time, which is forgotten here. */
    private suspend fun takeResigned(new: String): Boolean {
        val from = RESIGNED_SCOPE + new
        val resigned = dao.scopeBetween(from, "$from!") != null
        if (resigned) dao.dropScopesBetween(from, "$from!")
        return resigned
    }

    private suspend fun owePeers(root: String, list: ByteArray) {
        val chat = roots.of(root) ?: return
        for (peer in chat.peers) owe(chat.conversationId, peer, DevicesFrame(list, emptyList()))
    }

    private fun keys(rows: List<DeviceEntity>): List<Pair<String, ByteArray>> = rows.mapNotNull { row -> row.ik?.let { row.deviceDid to it } }.distinctBy { it.first }

    private fun names(list: DeviceListEntity, linked: List<Pair<String, ByteArray>>) = DeviceListBlob.devicesOf(list.blob).toSet() == linked.map { it.first }.toSet()

    private suspend fun sign(root: String, linked: List<Pair<String, ByteArray>>? = null): DeviceListEntity? {
        val named = linked ?: keys(dao.linkedDevicesOf(root))
        val version = ListVersions.next(dao.getList(root)?.takeIf { it.own }?.version) ?: return null.also { Logger.w(TAG, "A list version ran out of range") }
        val signed = signer.sign(root, version, named)
        return DeviceListEntity(root, own = true, version = version, tag = signed.tag, blob = signed.blob).also { dao.putList(it) }
    }

    private suspend fun handOverSpares(chat: OwnRootChat): List<SpareHandOver> = chat.peers.mapNotNull { spares.take(chat.root, it) }

    /** Owes [frame] to the peer root and to each of its linked devices (protocol 7.6: each device of each peer). */
    private suspend fun owe(conversationId: String, peer: String, frame: DevicesFrame, removal: Int = RemovalTelling.NONE) {
        for (recipient in devicesOf(peer)) {
            val now = clock()
            val queuedAt = control.queuedAt(ControlOutboxKind.DEVICES.name, conversationId, "", "", recipient)
            control.enqueue(
                MessageControlOutboxEntity(
                    kind = ControlOutboxKind.DEVICES.name,
                    conversationId = conversationId,
                    targetSenderDid = "",
                    targetWireId = "",
                    recipientDid = recipient,
                    queuedAt = if (queuedAt == null) now else maxOf(now, queuedAt + 1),
                    payload = DeviceFrames.devicesBody(frame).toString(),
                    // A row that has not left yet still tells of the removal its list takes in
                    removal = maxOf(removal, control.removalOf(conversationId, recipient) ?: RemovalTelling.NONE),
                ),
            )
        }
    }

    private object InPlace : DatabaseTransactionRunner {
        override suspend fun <R> invoke(block: suspend () -> R): R = block()
    }

    private companion object {
        const val TAG = "DEVICE_LINK"
        const val RESIGNED_SCOPE = "list-resigned:"

        /** How many moves of one root are followed. */
        const val MAX_MOVES = 32

        /** The scope prefix in `sync_revs` that marks a linked device given its ring tokens again: `rings-again:<own device id>`. */
        const val RINGS_AGAIN_SCOPE = "rings-again:"
    }
}

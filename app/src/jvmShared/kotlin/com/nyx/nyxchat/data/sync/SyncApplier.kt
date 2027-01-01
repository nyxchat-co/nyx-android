package com.nyx.nyxchat.data.sync

import com.nyx.nyxchat.data.devices.DeviceDirectory
import com.nyx.nyxchat.data.local.database.dao.DeviceDao
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.data.local.database.entity.SyncRevEntity
import com.nyx.nyxchat.domain.control.Revisions
import com.nyx.nyxchat.domain.devices.MainReplacedGuard
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.sync.SyncFrameApplier
import com.nyx.nyxchat.domain.sync.SyncItem
import com.nyx.nyxchat.domain.sync.SyncRules
import com.nyx.nyxchat.domain.sync.SyncWire
import com.nyx.nyxchat.utils.logging.Logger
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/** Takes the `sync` items that belong to linking, calls and payments: they are not applied by [SyncApplier] itself. */
fun interface OtherSyncItems {
    suspend fun take(from: OwnDeviceEntity, item: SyncItem.Other)
}

/**
 * Takes the items of a `sync` body that came over a link pair (protocol 7.7). The sender is the
 * device whose link DID the frame came from; a frame from any other DID is dropped. Every item
 * is checked against [SyncRules] before it is applied, and a `sent` group removal of a linked device only while that
 * device is in the list signed for our DID in the group, as the members check it, so a device that sends what it may not has
 * that item dropped and the rest of its frame applied. An item of a chat or setting is applied only
 * when its rev is above the one held; a `settings` item never lowers the level ([SyncStore.applySettings]).
 *
 * While the main device is replaced and unconfirmed ([MainReplacedGuard]), every item of the link pair is dropped, `unlink` and `account-delete` included.
 *
 * The items of linking, calls and payments reach [others] ([OtherSyncItems]) and are not applied here.
 */
@Singleton
class SyncApplier internal constructor(
    private val dao: DeviceDao,
    private val directory: DeviceDirectory,
    private val store: SyncStore,
    private val routes: SyncRoutes = SyncRoutes.LinkPair,
    private val mainReplaced: MainReplacedGuard = MainReplacedGuard.None,
    private val clock: () -> Long = System::currentTimeMillis,
    private val callWord: suspend (OwnDeviceEntity, SyncItem.Sent) -> Unit = { _, _ -> },
    private val others: suspend (OwnDeviceEntity, SyncItem.Other) -> Unit,
) : SyncFrameApplier {

    @Inject
    constructor(
        dao: DeviceDao,
        directory: DeviceDirectory,
        store: SyncStore,
        routes: SyncRoutes,
        others: dagger.Lazy<OtherSyncItems>,
        mainReplaced: MainReplacedGuard,
        words: dagger.Lazy<OwnDeviceCallWords>,
    ) : this(dao, directory, store, routes, mainReplaced, callWord = { device, item -> words.get().take(device, item) }, others = { device, item -> others.get().take(device, item) })

    /** Applies the items of [body] that [fromDid], the far end of a link pair, sent to [toDid], our end of it. */
    override suspend fun apply(fromDid: String, toDid: String, body: Any?) {
        val device = dao.ownDeviceByPeerLink(fromDid)?.takeIf { it.linkOurDid == toDid }
        if (device == null) {
            val conversation = routes.conversationOf(fromDid, toDid)
            when {
                conversation == null -> Logger.d(TAG, "Sync frame that did not arrive on a link pair dropped")
                mainReplaced.isReplaced.value -> Logger.w(TAG, "Sync frame dropped: the main device was replaced and the user has not confirmed")
                else -> applyInConversation(conversation, body)
            }
            return
        }
        // The main device showed another identity key: the old phone holds the link keys too, so nothing of the pair is taken until the user confirms
        if (mainReplaced.isReplaced.value) {
            Logger.w(TAG, "Sync frame dropped: the main device was replaced and the user has not confirmed")
            return
        }
        val receiverIsMain = directory.isMain()
        val late = LinkedHashSet<String>()
        var untaken: LevelNotTaken? = null
        for (item in SyncWire.parse(body)) {
            if (!SyncRules.mayTravel(item.t, senderIsMain = device.main, receiverIsMain = receiverIsMain)) {
                Logger.d(TAG, "Sync item dropped: its sender may not send it")
                continue
            }
            if (item is SyncItem.Sent && !device.main && SyncWire.typeOf(item) == DidCommTypes.GROUP_REMOVE && !dao.isListedInGroup(device.id, item.conv)) {
                Logger.w(TAG, "Sync item dropped: a group removal of a device that is not listed in the group")
                continue
            }
            if (!device.main && isRoster(item)) {
                Logger.w(TAG, "Sync item dropped: a member list from a linked device")
                continue
            }
            try {
                take(device, item)?.let(late::add)
            } catch (e: LevelNotTaken) {
                untaken = e
            }
        }
        if (late.isNotEmpty()) store.tellOfLate(late)
        // Thrown with the rest of the frame in: the journal runs the frame again, a bounded number of times, and every item is idempotent
        untaken?.let { throw it }
    }

    /**
     * A frame between our two devices on the mailboxes of [conversation] (Maximum). It carries items of that chat only: a
     * linking item or a setting, and an item of any other chat, is dropped, so a chat's mailbox never does what the link pair does.
     * Only a device in the list of this chat's root resolves to [conversation], so a group removal needs no check of its own here.
     */
    private suspend fun applyInConversation(conversation: String, body: Any?) {
        val receiverIsMain = directory.isMain()
        val late = LinkedHashSet<String>()
        for (item in SyncWire.parse(body)) {
            val conv = when (item) {
                is SyncItem.Sent -> item.conv
                is SyncItem.Recv -> item.conv
                is SyncItem.Read -> item.conv
                is SyncItem.Conv -> item.conv
                is SyncItem.LocalDelete -> item.conv
                else -> null
            }
            if (conv != conversation || !SyncRules.mayTravel(item.t, senderIsMain = !receiverIsMain, receiverIsMain = receiverIsMain)) {
                Logger.d(TAG, "Sync item dropped: it does not belong on this chat's mailboxes")
                continue
            }
            if (receiverIsMain && isRoster(item)) {
                Logger.w(TAG, "Sync item dropped: a member list from a linked device")
                continue
            }
            take(null, item)?.let(late::add)
        }
        if (late.isNotEmpty()) store.tellOfLate(late)
    }

    /** Applies [item]; returns the chat that got a message late with it ([SyncStore.deliverReceived]). */
    private suspend fun take(device: OwnDeviceEntity?, item: SyncItem): String? {
        when (item) {
            is SyncItem.Recv -> return store.deliverReceived(item.conv, item.from, item.receivedAt, JSONObject(item.inner))
            is SyncItem.Sent -> when {
                // A word of a ring is filed nowhere, and only the link pair of a device of ours brings one
                SyncWire.typeOf(item) == DidCommTypes.GCALL_HANDLED -> device?.let { callWord(it, item) }
                !store.storeSent(item.conv, JSONObject(item.inner)) -> Logger.d(TAG, "A sent item of a type no handler takes dropped")
            }
            is SyncItem.Read -> store.markRead(item.conv, item.until, item.ids)
            is SyncItem.Conv -> applyNewer("${SyncOutbox.CONV_SCOPE}${item.conv}", item.rev) { store.applyConv(item) }
            is SyncItem.LocalDelete -> store.deleteLocal(item.conv, item.ids)
            is SyncItem.Settings -> takeSettings(device, item)
            is SyncItem.Other -> device?.let { others(it, item) }
        }
        return null
    }

    private suspend fun takeSettings(device: OwnDeviceEntity?, item: SyncItem.Settings) {
        val fromMain = device?.main == true
        var untaken: LevelNotTaken? = null
        // The main device's level is taken as it comes, lowered too, and ordered apart from the rest: a change made here must not hide it
        if (fromMain) {
            try {
                item.level?.let { store.takeMainLevel(it, item.rev) }
            } catch (e: LevelNotTaken) {
                untaken = e
            }
        }
        applyNewer(SyncOutbox.SETTINGS_SCOPE, item.rev) {
            if (!fromMain) item.name?.takeIf { it.isNotBlank() }?.let { renameQueued(it) }
            store.applySettings(if (fromMain) SyncItem.Settings(item.rev, item.name, null) else item)
        }
        untaken?.let { throw it }
        // A linked device does not know what became of its raise, and the other linked ones did not hear of it. Only a main device answers
        if (device?.main == false && item.level != null && directory.isMain()) store.tellLevel()
    }

    /** A `settings` item still queued with another name would take a linked device's rename back, under the rev of an answer. */
    private suspend fun renameQueued(name: String) {
        for (device in dao.ownDevices()) {
            for (row in dao.syncItemsOf(device.id)) {
                val queued = SyncWire.parseItem(row.item) as? SyncItem.Settings ?: continue
                if (queued.name != null && queued.name != name) dao.rewriteSyncItem(row.id, SyncWire.encode(SyncItem.Settings(queued.rev, name, queued.level)).toString())
            }
        }
    }

    /** A member list names who may write in a group, so only the main device's is taken. */
    private fun isRoster(item: SyncItem): Boolean = item is SyncItem.Sent && SyncWire.typeOf(item) == DidCommTypes.GROUP_MEMBERS

    /**
     * Runs [apply] when [rev] is above the one held for [scope] and not past the ceiling of [Revisions]. The rev is kept after
     * it, so an apply that failed runs again with the frame.
     */
    private suspend fun applyNewer(scope: String, rev: Long, apply: suspend () -> Unit) {
        val now = clock()
        if (!Revisions.isSound(rev, now) || rev <= Revisions.held(dao.revOf(scope) ?: 0L, now)) return
        apply()
        if (rev > Revisions.held(dao.revOf(scope) ?: 0L, now)) dao.putRev(SyncRevEntity(scope, rev))
    }

    private companion object {
        const val TAG = "SYNC_FLOW"
    }
}

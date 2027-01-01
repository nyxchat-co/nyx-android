package com.nyx.nyxchat.data.sync

import com.nyx.nyxchat.data.devices.DeviceDirectory
import com.nyx.nyxchat.data.devices.OwnDeviceLists
import com.nyx.nyxchat.data.local.database.dao.DeviceDao
import com.nyx.nyxchat.data.local.database.dao.MAIN_HOLDS_SCOPE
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
import kotlinx.coroutines.CancellationException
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
 *
 * On the main device, what it took of a linked device's item goes on to the other linked ones ([SyncOutbox.passOn]):
 * an item that was refused or changed nothing does not. A linked device whose item shows it runs 1.0.3 is given its ring
 * tokens once more ([com.nyx.nyxchat.data.devices.OwnDeviceLists.giveRingTokensAgain]).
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
    private val takeName: suspend (String, Long?) -> Boolean = { name, rev -> store.setDisplayName(name, rev) },
    private val passOn: suspend (String, SyncItem, suspend () -> SyncItem?) -> Unit = { _, _, apply -> apply() },
    private val tellPicture: suspend (String?) -> Unit = {},
    private val heard103: suspend (ownDeviceId: String) -> Unit = {},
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
        outbox: dagger.Lazy<SyncOutbox>,
        lists: dagger.Lazy<OwnDeviceLists>,
    ) : this(
        dao,
        directory,
        store,
        routes,
        mainReplaced,
        callWord = { device, item -> words.get().take(device, item) },
        takeName = { name, rev -> outbox.get().takeName(name, rev) },
        passOn = { from, item, apply -> outbox.get().passOn(from, item, apply) },
        tellPicture = { conversationId -> outbox.get().pictureChanged(conversationId) },
        heard103 = { ownDeviceId -> lists.get().giveRingTokensAgain(ownDeviceId) },
        others = { device, item -> others.get().take(device, item) },
    )

    /** Applies the items of [body] that [fromDid], the far end of a link pair, sent to [toDid], our end of it. */
    override suspend fun apply(fromDid: String, toDid: String, body: Any?, via: String?) {
        val device = dao.ownDeviceByPeerLink(fromDid)?.takeIf { it.linkOurDid == toDid }
        if (device == null) {
            val conversation = routes.conversationOf(fromDid, toDid)
            when {
                conversation == null -> Logger.d(TAG, "Sync frame that did not arrive on a link pair dropped")
                mainReplaced.isReplaced.value -> Logger.w(TAG, "Sync frame dropped: the main device was replaced and the user has not confirmed")
                else -> applyInConversation(conversation, body, via)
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
        val items = SyncWire.parse(body)
        for (item in items) {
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
                take(device, item, device.id.takeUnless { device.main })?.let(late::add)
            } catch (e: LevelNotTaken) {
                untaken = e
            }
        }
        if (late.isNotEmpty()) store.tellOfLate(late)
        if (!device.main) noteVersion(device.id, items)
        // Thrown with the rest of the frame in: the journal runs the frame again, a bounded number of times, and every item is idempotent
        untaken?.let { throw it }
    }

    /**
     * A frame between our two devices on the mailboxes of [conversation] (Maximum). It carries items of that chat only: a
     * linking item or a setting, and an item of any other chat, is dropped, so a chat's mailbox never does what the link pair does.
     * Only a device in the list of this chat's root resolves to [conversation], so a group removal needs no check of its own here.
     * [via] names that device: an item of one we do not know is taken and passed on to nobody, since it could go back to it.
     */
    private suspend fun applyInConversation(conversation: String, body: Any?, via: String?) {
        val receiverIsMain = directory.isMain()
        val sender = via?.takeIf { receiverIsMain }?.let { dao.getDevice(it)?.ownerDeviceId }
        val late = LinkedHashSet<String>()
        val items = SyncWire.parse(body)
        for (item in items) {
            val conv = when (item) {
                is SyncItem.Sent -> item.conv
                is SyncItem.Recv -> item.conv
                is SyncItem.Read -> item.conv
                is SyncItem.Conv -> item.conv
                is SyncItem.LocalDelete -> item.conv
                // The one the person chose for a contact travels on that contact's mailbox; our own has no chat
                is SyncItem.Picture -> item.conv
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
            take(null, item, sender)?.let(late::add)
        }
        if (late.isNotEmpty()) store.tellOfLate(late)
        sender?.let { noteVersion(it, items) }
    }

    /** [items] came from the linked device [ownDeviceId]. What could not be done for it here is tried again at its next such item. */
    private suspend fun noteVersion(ownDeviceId: String, items: List<SyncItem>) {
        if (items.none(SyncWire::isOf103)) return
        try {
            heard103(ownDeviceId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "A linked device was not given its ring tokens again (${e.javaClass.simpleName})")
        }
    }

    /**
     * Applies [item]; returns the chat that got a message late with it ([SyncStore.deliverReceived]). [linked] is the linked
     * device whose item this main device takes, which is then passed on to the others; null for any other.
     */
    private suspend fun take(device: OwnDeviceEntity?, item: SyncItem, linked: String?): String? {
        when (item) {
            is SyncItem.Recv -> return store.deliverReceived(item.conv, item.from, item.receivedAt, JSONObject(item.inner))
            // A word of a ring is filed nowhere, and only the link pair of a device of ours brings one
            is SyncItem.Sent -> if (SyncWire.typeOf(item) == DidCommTypes.GCALL_HANDLED) {
                device?.let { callWord(it, item) }
            } else {
                passing(linked, item) {
                    item.takeIf { store.storeSent(item.conv, JSONObject(item.inner), item.sentAt) }.also { if (it == null) Logger.d(TAG, "A sent item of a type no handler takes dropped") }
                }
            }
            is SyncItem.Read -> passing(linked, item) { item.takeIf { store.markRead(item.conv, item.until, item.ids) } }
            is SyncItem.Conv -> takeConv(item, linked)
            is SyncItem.LocalDelete -> passing(linked, item) { item.takeIf { store.deleteLocal(item.conv, item.ids) } }
            is SyncItem.Settings -> takeSettings(device, item, linked)
            is SyncItem.Picture -> takePicture(item, linked)
            is SyncItem.Other -> device?.let { others(it, item) }
        }
        return null
    }

    /**
     * The state of a chat is ordered by its rev, but a picture switched off holds whatever came since: a sync never switches it
     * back on, so no other change can have overtaken it. It is then applied and passed on alone, the rest staying as it is. One
     * under a rev past the ceiling of [Revisions] is neither.
     */
    private suspend fun takeConv(item: SyncItem.Conv, linked: String?) {
        var ordered = false
        applyNewer("${SyncOutbox.CONV_SCOPE}${item.conv}", item.rev) {
            ordered = true
            passing(linked, item) { item.takeIf { store.applyConv(item) } }
        }
        if (!ordered && item.shareAvatar == false && Revisions.isSound(item.rev, clock())) passing(linked, item) { item.takeIf { store.stopSharingAvatar(item.conv) } }
    }

    /** A picture takes a while to make anew, so what is held for it is read again where it is written. */
    private suspend fun takePicture(item: SyncItem.Picture, linked: String?) {
        val scope = "${SyncOutbox.PICTURE_SCOPE}${item.conv.orEmpty()}"
        var kept = false
        applyNewer(scope, item.rev) {
            // Queued for the others as it is written: a lock or a kill leaves both or neither, and the frame that runs again does both
            store.applyPicture(item, claim = { claim(scope, item.rev) }, keptHere = { kept = true }) { stored -> passing(linked, item) { stored } }
        }
        // The other device holds the rev of the one it sent, so the one that stayed goes to it above that
        if (kept) tellPicture(item.conv)
    }

    /** Holds [rev] for [scope] if it is above what is held. Done as the picture is written, so that one saved here from then on goes out above it. */
    private suspend fun claim(scope: String, rev: Long) = (rev > Revisions.held(dao.revOf(scope) ?: 0L, clock())).also { if (it) dao.putRev(SyncRevEntity(scope, rev)) }

    private suspend fun passing(linked: String?, item: SyncItem, apply: suspend () -> SyncItem?) {
        if (linked == null) apply() else passOn(linked, item, apply)
    }

    private suspend fun takeSettings(device: OwnDeviceEntity?, item: SyncItem.Settings, linked: String?) {
        val fromMain = device?.main == true
        // Kept whatever the rest of the item is ordered by: one told again carries a rev already applied
        if (fromMain && item.holdsUnmoved) dao.putRev(SyncRevEntity(MAIN_HOLDS_SCOPE, 1))
        var untaken: LevelNotTaken? = null
        // A name whose revision is far past our clock would outrank every later rename, here and at the contacts
        val name = item.name?.takeIf { it.isNotBlank() && Revisions.isSound(item.nameRev ?: 0, clock()) }
        // One that says when it was chosen is ordered by that alone, in the one step of [takeName], whatever the rest of the settings is ordered by
        if (name != null && item.nameRev != null) {
            // Nothing has checked the rev of the item here: what is passed on names none ahead of our clock
            passing(linked, item) { SyncItem.Settings(minOf(item.rev, clock()), name, null, item.nameRev).takeIf { takeName(name, item.nameRev) } }
        }
        // The main device's level is taken as it comes, lowered too, and ordered apart from the rest: a change made here must not hide it
        if (fromMain) {
            try {
                item.level?.let { store.takeMainLevel(it, item.rev) }
            } catch (e: LevelNotTaken) {
                untaken = e
            }
        }
        applyNewer(SyncOutbox.SETTINGS_SCOPE, item.rev) {
            passing(linked, item) {
                // The name goes under the outbox's lock and the level outside it: taking a level over waits for a change that may queue
                // A device of 1.0 names no rev for a name
                val taken = name != null && item.nameRev == null && takeName(name, null)
                store.applySettings(SyncItem.Settings(item.rev, null, item.level.takeUnless { fromMain }))
                // The name alone: the level a linked device hears is the main one's, which tells it itself
                SyncItem.Settings(item.rev, name, null).takeIf { taken }
            }
        }
        untaken?.let { throw it }
        // A linked device does not know what became of its raise, and the other linked ones did not hear of it. Only a main device answers
        if (device?.main == false && item.level != null && directory.isMain()) store.tellLevel()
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

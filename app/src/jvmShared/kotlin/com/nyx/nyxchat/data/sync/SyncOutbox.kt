package com.nyx.nyxchat.data.sync

import com.nyx.nyxchat.data.devices.DeviceDirectory
import com.nyx.nyxchat.data.local.database.dao.DeviceDao
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.data.local.database.entity.SyncOutboxEntity
import com.nyx.nyxchat.data.local.database.entity.SyncRevEntity
import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.control.ChatDeleteCodec
import com.nyx.nyxchat.domain.control.ControlWire
import com.nyx.nyxchat.domain.control.Revisions
import com.nyx.nyxchat.domain.control.WireResult
import com.nyx.nyxchat.domain.devices.ContactRow
import com.nyx.nyxchat.domain.devices.DeviceFrames
import com.nyx.nyxchat.domain.devices.JoinProgress
import com.nyx.nyxchat.domain.devices.LinkItems
import com.nyx.nyxchat.domain.devices.MainReplacedGuard
import com.nyx.nyxchat.domain.devices.OwnLists
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.storage.StorageClock
import com.nyx.nyxchat.domain.sync.HeardAction
import com.nyx.nyxchat.domain.sync.QueuedLeave
import com.nyx.nyxchat.domain.sync.SentSync
import com.nyx.nyxchat.domain.sync.SyncItem
import com.nyx.nyxchat.domain.sync.SyncRules
import com.nyx.nyxchat.domain.sync.SyncWire
import com.nyx.nyxchat.domain.whistle.ChatSpacing
import com.nyx.nyxchat.domain.whistle.MailboxHold
import com.nyx.nyxchat.domain.whistle.MailboxReach
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONException
import org.json.JSONObject
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.EmptyCoroutineContext

/** The chats this device made since it was paired, as `contact` rows. */
interface ContactSource {
    /** The ids of the chats of ours, or of [only] when it is one of them. Reads no rows of the chats. */
    suspend fun chats(only: String?): List<String>

    /** [chats] for the direct chats whose other person has not answered yet. */
    suspend fun waiting(only: String?): List<String> = emptyList()

    /** The rows of the chat [conversation], or null when it has none. */
    suspend fun rows(conversation: String): ContactRow?

    /** Files the chats of [items] this device does not have yet; the ids of the chats it filed. */
    suspend fun file(items: List<ContactRow>): List<String>

    object None : ContactSource {
        override suspend fun chats(only: String?): List<String> = emptyList()

        override suspend fun rows(conversation: String): ContactRow? = null

        override suspend fun file(items: List<ContactRow>): List<String> = emptyList()
    }
}

/**
 * The durable per-device queue of `sync` items (protocol 7.7) and the way they leave. An item is
 * owed to each other device of the account that may take it ([SyncRules]); an account of one device
 * has no row in `own_devices`, so nothing is stored and nothing is sent for it.
 *
 * Items travel over the link pair of the device, which never wakes, and never alone: they leave
 * behind a user frame ([sent], and [userFrame] for the frames that are not a send) or when the connection comes up ([flush]).
 * The other change items ([conversationsChanged], [localDelete], [settingsChanged]) are queued and wait for one of those.
 * At Maximum a chat's items go between that chat's own mailboxes, and a pass writes out of a held mailbox ([MailboxHold]) only
 * what its trigger takes there ([Trigger]): a connection that wrote to the mailboxes of several chats would link them in time.
 * A `read` waits in the queue for one of those, since a frame of its own would tell the mediator
 * when a chat was opened. An item is removed once the mediator ACKed the frame that carried it, or
 * refused it for good; an item that cannot go stays.
 */
@Singleton
class SyncOutbox internal constructor(
    private val dao: DeviceDao,
    private val directory: DeviceDirectory,
    private val store: SyncStore,
    private val wire: ControlWire,
    private val routes: SyncRoutes = SyncRoutes.LinkPair,
    private val mainReplaced: MainReplacedGuard = MainReplacedGuard.None,
    private val contacts: ContactSource = ContactSource.None,
    private val scope: CoroutineScope? = null,
    private val joining: () -> Boolean = { false },
    private val mailboxes: MailboxHold = MailboxHold.None,
    private val spacing: ChatSpacing = ChatSpacing.None,
    private val clock: () -> Long,
) : SentSync {

    @Inject
    constructor(
        dao: DeviceDao,
        directory: DeviceDirectory,
        store: SyncStore,
        wire: ControlWire,
        routes: SyncRoutes,
        mainReplaced: MainReplacedGuard,
        contacts: ContactSource,
        @ApplicationScope scope: CoroutineScope,
        progress: JoinProgress,
        clock: StorageClock,
        mailboxes: MailboxHold,
        spacing: ChatSpacing,
    ) : this(dao, directory, store, wire, routes, mainReplaced, contacts, scope, { progress.step.value.underway }, mailboxes, spacing, clock::nowMillis)

    private val passLock = Mutex()
    private val revLock = Mutex()

    @Volatile private var soonJob: Job? = null

    override suspend fun sent(conversationId: String, envelope: String, createdAt: Long) = guarded {
        val inner = innerOf(envelope, createdAt) ?: return@guarded
        val note = store.isNote(conversationId)
        val conv = if (note) Conversation.NOTE_TO_SELF_SYNC_ID else conversationId
        // A chat the other device does not know yet goes ahead of its first message; the note is every device's own
        if (!note) announceContacts(conversationId)
        if (enqueue(SyncItem.Sent(conv, inner))) {
            if (note) passNote() else passChat(conv)
        }
    }

    /**
     * A note to self goes on the link pair of every other device. At Maximum those are mailboxes of their own, so the devices
     * after the first follow it a gap apart ([ChatSpacing]), without holding up the person's send.
     */
    private suspend fun passNote() {
        val devices = dao.ownDevices()
        if (!routes.perConversation() || devices.size < 2) return passChat(Conversation.NOTE_TO_SELF_SYNC_ID)
        val frame = Trigger.Frame(Conversation.NOTE_TO_SELF_SYNC_ID, dial = false)
        pass(frame, only = devices.first().id)
        val others: suspend () -> Unit = {
            guarded {
                for (device in devices.drop(1)) {
                    spacing.next()
                    pass(frame, only = device.id)
                }
            }
        }
        if (scope == null) others() else scope.launch(MailboxReach.current() ?: EmptyCoroutineContext) { others() }
    }

    /** Reads the mailboxes of [conversationId] while it stands: once it is deleted nothing else names them. */
    override suspend fun chatDeleting(conversationId: String) = guarded {
        if (!routes.perConversation()) return@guarded
        gone[conversationId] = viaFor(conversationId)
    }

    /** The mailboxes, ours and each device's, of [conversationId] as they are now, for a row that outlives the chat. */
    private suspend fun viaFor(conversationId: String): Map<String, Via> = dao.ownDevices().mapNotNull { device ->
        routes.pairOf(device, conversationId)?.let { (ours, theirs) -> device.id to Via(ours, theirs, mailbox = mailboxes.holds(ours)) }
    }.toMap()

    /**
     * The chat [conversationId] was deleted for everyone here: the other devices delete it as the peer's own `chat-delete` would.
     * The person's own delete, so its mailbox is dialled. The mailboxes stay with the queued row ([VIA]) until it goes.
     */
    override suspend fun chatDeleted(conversationId: String) = guarded {
        val via = gone.remove(conversationId).orEmpty()
        if (!enqueue(act(conversationId, ChatDeleteCodec.TYPE_CHAT_DELETE, JSONObject()), via)) return@guarded
        if (via.isNotEmpty()) withTimeoutOrNull(LEAVE_WAIT_MS) { pass(Trigger.Frame(conversationId, dial = true)) } else passChat(conversationId)
    }

    override suspend fun memberRemoved(groupId: String, memberDid: String, heard: HeardAction?) {
        if (heard != null && !directory.isMain()) return
        enqueue(act(groupId, DidCommTypes.GROUP_REMOVE, JSONObject().put("group_id", groupId).put("did", memberDid), heard))
    }

    override suspend fun groupLeft(groupId: String, erase: Boolean, heard: HeardAction?) {
        // At Maximum the leave was queued before the group went, with its mailboxes: one with none has nothing to leave on
        if (routes.perConversation()) return dropLeavesOf(groupId) { !JSONObject(it.item).has(VIA) }
        queueLeave(groupId, erase, heard)
    }

    override suspend fun leaving(groupId: String, erase: Boolean, heard: HeardAction?) = guarded {
        if (!routes.perConversation()) return@guarded
        // One queued by a leave that was cut off is replaced
        dropLeavesOf(groupId)
        // The person's own leave, which closes the mailbox behind it: its link is dialled. One that does not go stays with
        // its mailboxes ([VIA]), which live until it went
        if (queueLeave(groupId, erase, heard, viaFor(groupId))) withTimeoutOrNull(LEAVE_WAIT_MS) { pass(Trigger.Frame(groupId, dial = true)) }
    }

    private suspend fun queueLeave(groupId: String, erase: Boolean, heard: HeardAction?, via: Map<String, Via> = emptyMap()): Boolean {
        if (heard != null && !directory.isMain()) return false
        return enqueue(act(groupId, DidCommTypes.GROUP_LEAVE, JSONObject().put("group_id", groupId).put("erase", erase), heard), via)
    }

    override suspend fun actSent(conversationId: String) = guarded {
        withTimeoutOrNull(LEAVE_WAIT_MS) { pass(Trigger.Frame(conversationId, dial = true)) }
        Unit
    }

    /** Drops the queued leaves of [groupId] that [which] names. */
    private suspend fun dropLeavesOf(groupId: String, which: (SyncOutboxEntity) -> Boolean = { true }) {
        for ((row, item) in leaveRows()) if (item.conv == groupId && which(row)) dao.removeSyncItem(row.id)
    }

    override suspend fun queuedLeaves(): List<QueuedLeave> = leaveRows().map { (_, item) ->
        val inner = JSONObject(item.inner)
        val body = JSONObject(inner.getString("body"))
        QueuedLeave(item.conv, erase = body.optBoolean("erase"), at = inner.getLong("created_time"))
    }.distinct()

    private suspend fun leaveRows(): List<Pair<SyncOutboxEntity, SyncItem.Sent>> = dao.ownDevices().flatMap { dao.syncItemsOf(it.id) }.mapNotNull { row ->
        (SyncWire.parseItem(row.item) as? SyncItem.Sent)?.takeIf { SyncWire.typeOf(it) == DidCommTypes.GROUP_LEAVE }?.let { row to it }
    }

    override suspend fun chatMade() = soon { if (routes.perConversation()) guarded { announceContacts(null) } else flush() }

    override suspend fun joined(groupId: String) = dao.dropRev("$CONTACT_SCOPE$groupId")

    override suspend fun rosterSent(groupId: String, envelope: String) = guarded {
        if (directory.isMain()) innerOf(envelope, clock())?.let { enqueue(SyncItem.Sent(groupId, it)) }
    }

    override suspend fun flushChat(conversationId: String) = guarded { passChat(conversationId) }

    /** A frame of [type] in [conversationId] that no peer got in this form; [heard] keeps its id and time, by which a device tells an old leave. */
    private fun act(conversationId: String, type: String, body: JSONObject, heard: HeardAction? = null): SyncItem.Sent {
        val inner = JSONObject()
            .put("id", heard?.id ?: UUID.randomUUID().toString())
            .put("type", type)
            .put("body", body.toString())
            .put("created_time", heard?.at ?: clock())
        return SyncItem.Sent(conversationId, inner.toString())
    }

    /**
     * A message a stale sender missed us with, relayed to the linked devices by the main device ([StaleListRelay]). Fails when
     * it cannot be queued: the message is acknowledged after this.
     */
    suspend fun relay(conversationId: String, from: String, receivedAt: Long, inner: String) {
        // Behind an inbound frame, so it only waits: it leaves behind the next user frame of the chat or at a connect
        announceContacts(conversationId)
        if (enqueue(SyncItem.Recv(conversationId, from, receivedAt, inner))) flushSoon()
    }

    /** The chat was read up to [until]; a read still queued for it is replaced when this one is later. Waits for a frame to leave behind. */
    override suspend fun read(conversationId: String, until: Long) = guarded {
        if (enqueue(SyncItem.Read(syncIdOf(conversationId), until))) flushSoon()
    }

    /** The mute, pin, archive, block or nickname of each of [conversationIds] changed: its state goes out under a higher rev. */
    override suspend fun conversationsChanged(conversationIds: List<String>) = guarded {
        for (id in conversationIds) {
            if (dao.ownDevices().isEmpty()) return@guarded
            val state = store.conversationState(id) ?: continue
            val conv = syncIdOf(id)
            if (enqueue(SyncItem.Conv(conv, nextRev("$CONV_SCOPE$conv"), state.muteUntil, state.pinned, state.archived, state.blocked, state.nickname))) flushSoon()
        }
    }

    /** The id of [conversationId] in an item: the note to self has one id on every device. */
    private suspend fun syncIdOf(conversationId: String) = if (store.isNote(conversationId)) Conversation.NOTE_TO_SELF_SYNC_ID else conversationId

    override suspend fun wireIdsOf(conversationId: String, messageIds: List<String>): List<String> = if (dao.ownDevices().isEmpty()) emptyList() else store.wireIdsOf(conversationId, messageIds)

    /** [wireIds] of [conversationId] were deleted here only. */
    override suspend fun localDelete(conversationId: String, wireIds: List<String>) = guarded {
        val conv = syncIdOf(conversationId)
        var queued = false
        wireIds.chunked(SyncWire.MAX_IDS).forEach { if (enqueue(SyncItem.LocalDelete(conv, it))) queued = true }
        if (queued) flushSoon()
    }

    /** [item] of linking, calls or payments, owed to every device that may take it, and sent now. */
    suspend fun queue(item: SyncItem) = guarded { if (queueAll(item)) flushLinking() }

    /** [queue] for what the person just asked for: at Maximum it may dial a link pair that is a mailbox. */
    suspend fun queueByPerson(item: SyncItem) = guarded { if (queueAll(item)) linking(Trigger.Person(null)) }

    private suspend fun queueAll(item: SyncItem): Boolean {
        var queued = false
        for (piece in pieces(item)) if (enqueue(piece)) queued = true
        return queued
    }

    /** [items], in order, owed to the one device [ownDeviceId] only, and sent now: the snapshot of a new device is for it alone. */
    suspend fun queueFor(ownDeviceId: String, items: List<SyncItem>) = guarded {
        queueQuietFor(ownDeviceId, items)
        flushLinking()
    }

    /** [queueFor] for what the person just asked for: at Maximum it may dial that device's link pair when it is a mailbox. [onQueued] runs before the send. */
    suspend fun queueForByPerson(ownDeviceId: String, items: List<SyncItem>, onQueued: () -> Unit = {}) = guarded {
        queueQuietFor(ownDeviceId, items)
        snapshot?.takeIf { it.ownDeviceId == ownDeviceId }?.let {
            snapshot = null
            queueQuietFor(ownDeviceId, it.madeMeanwhile.mapNotNull { conv -> contacts.rows(conv) }.map { row -> LinkItems.contact(listOf(row)) })
        }
        onQueued()
        linking(Trigger.Person(ownDeviceId))
    }

    /**
     * The snapshot of [ownDeviceId] is about to be read. The chats there are now are in it; one made from here on goes to that device behind
     * the snapshot, which is filed only on a device that has no chat yet.
     */
    suspend fun snapshotBegins(ownDeviceId: String) = guarded {
        val begun = Snapshot(ownDeviceId)
        snapshot = begun
        announceContacts(null)
        begun.madeMeanwhile.clear()
    }

    private class Snapshot(val ownDeviceId: String) {
        val madeMeanwhile: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    }

    /** The snapshot being made, until it is queued. */
    @Volatile private var snapshot: Snapshot? = null

    /** Queues [items] for [ownDeviceId] without sending them, for a caller that writes more with them. Fails when they cannot be queued. */
    suspend fun queueQuietFor(ownDeviceId: String, items: List<SyncItem>) {
        val device = dao.ownDeviceById(ownDeviceId) ?: return
        val main = directory.isMain()
        for (item in items.flatMap(::pieces)) {
            if (!SyncRules.mayTravel(item.t, senderIsMain = main, receiverIsMain = device.main)) continue
            val json = SyncWire.encode(item).toString()
            if (dao.countSyncItem(device.id, json) == 0) dao.enqueueSync(SyncOutboxEntity(ownDeviceId = device.id, item = json, queuedAt = clock()))
        }
    }

    /** Whether every item owed to [ownDeviceId] over the link pair has been taken by the mediator. */
    suspend fun nothingOwedTo(ownDeviceId: String): Boolean = owedOnPair(ownDeviceId).isEmpty()

    /** How many items are still owed to [ownDeviceId] over the link pair. */
    suspend fun owedTo(ownDeviceId: String): Int = owedOnPair(ownDeviceId).size

    /** At Maximum a chat's items wait for that chat's mailbox, which a new device may not have yet: they are no sign the link pair is stuck. */
    private suspend fun owedOnPair(ownDeviceId: String): List<SyncOutboxEntity> {
        val rows = dao.syncItemsOf(ownDeviceId)
        if (!routes.perConversation()) return rows
        return rows.filter {
            val conversation = scopeOf(it).conversation
            conversation == null || conversation == Conversation.NOTE_TO_SELF_SYNC_ID
        }
    }

    /** The account's name or level changed on this device; what a queued item of the account's settings still holds stays in the one that leaves. */
    override suspend fun settingsChanged(name: String?, level: String?): Long? {
        var queued: Long? = null
        guarded {
            if (name == null && level == null || dao.ownDevices().isEmpty()) return@guarded
            val rev = nextRev(SETTINGS_SCOPE)
            if (!enqueue(SyncItem.Settings(rev, name, level))) return@guarded
            queued = rev
            flushSoon()
        }
        return queued
    }

    /**
     * Queues [item] without sending it: the call ring tokens, which come out of a receive and must not put a frame on the link pair
     * then, and what is written together with more. Fails when it cannot be queued.
     */
    suspend fun queueQuiet(item: SyncItem) {
        for (piece in pieces(item)) enqueue(piece)
    }

    /**
     * A user frame that is not a send went out. With one link pair every owed item may leave behind it; at Maximum it belongs to one
     * chat the outbox does not know here, so nothing leaves and the items wait for a send of their chat or a connect.
     */
    override suspend fun userFrame() {
        if (!routes.perConversation()) flush()
    }

    override suspend fun fromMailbox(did: String, queuedBy: Long) = guarded { pass(Trigger.LinkUp(did, queuedBy)) }

    override suspend fun linkPairHeard() {
        val from = MailboxReach.current()?.mailbox ?: return
        guarded { pass(Trigger.Caused(from)) }
    }

    /** Sends every owed item that no held mailbox carries. Called behind a user frame and when the connection comes up. */
    override suspend fun flush() = guarded {
        if (dao.ownDevices().isEmpty()) return@guarded
        announceContacts(null)
        pass(Trigger.Owed(linkingOnly = false))
    }

    /** Sends the items of linking; those of the chats go with them only where all share the link pair. A request at Maximum would otherwise write to the mailbox of every chat at once. */
    suspend fun flushLinking() = guarded { linking(Trigger.Owed(linkingOnly = true)) }

    private suspend fun linking(trigger: Trigger) {
        announceContacts(null)
        pass(trigger)
    }

    /**
     * Below Maximum the items that wait for a user frame leave after [FLUSH_DEBOUNCE_MS], one pass for all that came in meanwhile: the other
     * devices should not be a whole conversation behind. At Maximum they wait for a frame of their chat, since a frame of their own would
     * tell the mediator when a chat was opened or muted.
     */
    private fun flushSoon() {
        if (!routes.perConversation()) soon { flush() }
    }

    private fun soon(run: suspend () -> Unit) {
        if (scope == null || soonJob?.isActive == true) return
        soonJob = scope.launch {
            delay(FLUSH_DEBOUNCE_MS)
            // What comes in while this one is sending may not be in it, and has the next
            soonJob = null
            run()
        }
    }

    /** A user frame of [conversationId] went out: at Maximum only the items of that chat leave with it. */
    private suspend fun passChat(conversationId: String) {
        pass(Trigger.Frame(conversationId, dial = false))
    }

    /** The mailboxes of the chats being deleted, by chat and device, read while the chats stood. */
    private val gone = java.util.concurrent.ConcurrentHashMap<String, Map<String, Via>>()

    /** The mailboxes a queued row of a chat that is gone leaves on, and whether ours was held, a mailbox, when they were read. */
    private class Via(val ours: String, val theirs: String, val mailbox: Boolean)

    /** What made a pass, which says what it may write out of a held mailbox of ours. */
    private sealed interface Trigger {
        /** Whether the pass takes the items of [conversation], null for those of no chat, where they go out on the main connection. */
        fun takes(conversation: String?): Boolean

        /** A connection or a change: nothing goes out of a held mailbox. */
        class Owed(val linkingOnly: Boolean) : Trigger {
            override fun takes(conversation: String?) = !linkingOnly || conversation == null
        }

        /** A frame of [conversation] went out, or with [dial] is about to close its mailbox. */
        class Frame(val conversation: String, val dial: Boolean) : Trigger {
            override fun takes(conversation: String?) = conversation == this.conversation
        }

        /** The link of our mailbox [did] came up: what was queued by [queuedBy] and goes out from it. */
        class LinkUp(val did: String, val queuedBy: Long) : Trigger {
            override fun takes(conversation: String?) = false
        }

        /** A frame of the mailbox [did] caused it, or arrived on it: that link pair alone, and nothing is dialled. */
        class Caused(val did: String?) : Trigger {
            override fun takes(conversation: String?) = conversation == null
        }

        /** The person linked, unlinked, signed out or asked for something: the link pair of [deviceId], every one when null. */
        class Person(val deviceId: String?) : Trigger {
            override fun takes(conversation: String?) = conversation == null
        }
    }

    /**
     * Whether a pass of [trigger] writes the items of [conversation] to [device] out of the held mailbox [ourDid]: null when it
     * does not, else whether it may dial the link. Only what the person does dials.
     */
    private fun heldDial(trigger: Trigger, device: OwnDeviceEntity, conversation: String?, ourDid: String): Boolean? = when (trigger) {
        is Trigger.Owed -> null
        // A note to self is the person's own message, and no other frame goes to the link pair for it. The rest of what
        // the pair owes leaves behind it.
        is Trigger.Frame -> when {
            trigger.takes(conversation) -> trigger.dial || conversation == Conversation.NOTE_TO_SELF_SYNC_ID
            else -> false.takeIf { conversation == null && trigger.conversation == Conversation.NOTE_TO_SELF_SYNC_ID && ourDid == device.linkOurDid }
        }
        is Trigger.LinkUp -> false.takeIf { ourDid == trigger.did }
        is Trigger.Caused -> false.takeIf { conversation == null && ourDid == trigger.did }
        is Trigger.Person -> true.takeIf { conversation == null && (trigger.deviceId == null || trigger.deviceId == device.id) }
    }

    /**
     * One pass over the devices, or over [only] one. Nothing leaves while the main device is thought replaced.
     *
     * Under a bound [MailboxReach] what runs was caused by a frame of a mailbox, or is a turn that dials nothing: a send's
     * frame loses its dial and keeps the reach, and nothing is written outside the mailbox it arrived on.
     */
    private suspend fun pass(trigger: Trigger, only: String? = null) {
        if (mainReplaced.isReplaced.value) return
        val reach = MailboxReach.current()
        val taken = when {
            reach == null -> trigger
            trigger is Trigger.Person -> Trigger.Caused(reach.mailbox)
            trigger is Trigger.Frame -> Trigger.Frame(trigger.conversation, dial = false)
            else -> trigger
        }
        // What a pass may send is what its trigger takes, whoever happens to run it
        withContext(if (reach != null && taken is Trigger.Frame) reach else MailboxReach.Unbound) {
            passLock.withLock {
                dao.removeSyncCopiesBefore(clock() - COPY_MAX_AGE_MS)
                dao.removeSyncStateOfGoneChatsBefore(clock() - COPY_MAX_AGE_MS)
                for (device in dao.ownDevices()) {
                    if (only != null && device.id != only) continue
                    if (!deliver(device, taken, from = reach?.mailbox)) break
                }
            }
        }
    }

    /**
     * Queues a `contact` item for each chat of ours the other devices have not been told of: [only], or every chat. The first time it
     * runs every chat there is counts as told, since the snapshot of the link carries them ([snapshotBegins]).
     *
     * A chat that still waits for the other person goes to a computer alone, and again once it is active: an app of 1.0 leaves a chat it
     * holds as it is, and would show it waiting for good. No computer runs 1.0.
     */
    private suspend fun announceContacts(only: String?) {
        // Until the snapshot is filed the chats of this device are not all here, and what is here would be counted as told
        if (dao.ownDevices().isEmpty() || joining()) return
        val seeded = dao.revOf(CONTACT_SEEDED) != null
        val which = if (seeded) only else null
        for (conv in contacts.waiting(which)) tell(conv, "$WAITING_SCOPE$conv", counted = !seeded) { it.platform == COMPUTER }
        for (conv in contacts.chats(which)) tell(conv, "$CONTACT_SCOPE$conv", counted = !seeded) { true }
        if (!seeded) dao.putRev(SyncRevEntity(CONTACT_SEEDED, 1))
    }

    /** Tells the devices [which] takes of [conv], unless [scope] says they were told; [counted] only marks it so. */
    private suspend fun tell(conv: String, scope: String, counted: Boolean, which: (OwnDeviceEntity) -> Boolean) {
        if (dao.revOf(scope) != null) return
        if (!counted) {
            val row = contacts.rows(conv) ?: return
            enqueue(LinkItems.contact(listOf(row))) { which(it) && !awaitsSnapshot(it, conv) }
        }
        dao.putRev(SyncRevEntity(scope, 1))
    }

    /** Whether [device] is still to get its snapshot: that carries [conv], or [conv] follows it. */
    private fun awaitsSnapshot(device: OwnDeviceEntity, conv: String): Boolean {
        val begun = snapshot?.takeIf { it.ownDeviceId == device.id }
        begun?.madeMeanwhile?.add(conv)
        // A device has no name until it has answered the link, and the snapshot is made after that
        return begun != null || (!device.main && device.name.isBlank())
    }

    /** A failure here costs the sync, never the send or the pass that called: it is logged and the items stay queued. */
    private suspend fun guarded(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "Sync failed: ${e.javaClass.simpleName}")
        }
    }

    /**
     * False when the pass is to end: nothing can be sent now. At Maximum the rows of each chat go between that chat's mailboxes
     * of the two devices, one chat to a frame; the rest goes on the link pair, one root to a frame. A held mailbox that is down
     * holds its own items only, and the pass goes on.
     */
    private suspend fun deliver(device: OwnDeviceEntity, trigger: Trigger, from: String?): Boolean {
        val rows = dao.syncItemsOf(device.id)
        if (!routes.perConversation()) return trigger is Trigger.LinkUp || sendRows(rows, device.linkOurDid, device.linkPeerDid)
        for ((scope, group) in rows.groupBy(::scopeOf)) {
            val conversation = scope.conversation
            // The note is no chat's mailbox: its items go on the link pair, behind a frame of their own
            val linkPair = device.linkOurDid to device.linkPeerDid
            val named = if (conversation == null || conversation == Conversation.NOTE_TO_SELF_SYNC_ID) linkPair else routes.pairOf(device, conversation)
            val via = if (named == null) viaOf(group) else null
            val pair = named ?: via?.let { it.ours to it.theirs }
            if (via != null && via.mailbox && !mailboxes.holds(via.ours)) {
                // The mailbox the row was to leave from is gone for good, and no other carries a chat's item
                group.forEach { dao.removeSyncItem(it.id) }
                continue
            }
            if (pair == null) {
                // A message a stale sender missed is not relayed before the chat's mailbox exists; the rest waits for it
                group.filter { SyncWire.parseItem(it.item) is SyncItem.Recv }.forEach { dao.removeSyncItem(it.id) }
                continue
            }
            val rows = if (carriesReports(trigger, pair.first)) group else group.filterNot(::isKeysReport)
            if (!mailboxes.holds(pair.first)) {
                // Nothing on the main connection behind a frame of a mailbox, which would tie the two in time
                if (from == null && trigger.takes(conversation) && !sendRows(rows, pair.first, pair.second)) return false
                continue
            }
            val dial = heldDial(trigger, device, conversation, pair.first) ?: continue
            if (trigger is Trigger.Person) dialledForPerson[pair.first] = clock()
            val due = if (trigger is Trigger.LinkUp) rows.filter { it.queuedAt <= trigger.queuedBy } else rows
            sendRows(due, pair.first, pair.second, dial)
        }
        return true
    }

    /**
     * Whether a pass of [trigger] may take the reports of this device's keys that wait for the pair of [ourDid]. A report names a mailbox just
     * made, so it goes when the link of the pair comes up by itself, and not when the person had it dialled.
     */
    private fun carriesReports(trigger: Trigger, ourDid: String): Boolean = when (trigger) {
        is Trigger.Owed -> true
        is Trigger.LinkUp -> dialledForPerson[ourDid].let { it == null || clock() - it !in 0..PERSON_DIAL_MS }
        is Trigger.Frame, is Trigger.Caused, is Trigger.Person -> false
    }

    /** When the mailbox of a link pair was last dialled for the person, by our DID. */
    private val dialledForPerson = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private suspend fun sendRows(rows: List<SyncOutboxEntity>, ourDid: String, peerDid: String, dial: Boolean = true): Boolean {
        for (batch in batches(rows)) {
            val body = JSONObject().put("items", org.json.JSONArray(batch.map { row -> JSONObject(row.item).apply { remove(VIA) } }))
            val envelope = DeviceFrames.frameOf(SyncWire.TYPE, body.toString(), ourDid, peerDid)
            when (wire.send(envelope, ourDid, peerDid, dial)) {
                WireResult.ACKED, WireResult.REFUSED -> batch.forEach { dao.removeSyncItem(it.id) }
                WireResult.NO_SESSION, WireResult.UNCONFIRMED, WireResult.UNPAID -> return true
                WireResult.HELD -> return false
            }
        }
        return true
    }

    /** The mailboxes a row of a chat that is gone keeps, or null. */
    private fun viaOf(rows: List<SyncOutboxEntity>): Via? = rows.firstNotNullOfOrNull { row ->
        JSONObject(row.item).optJSONArray(VIA)?.let { Via(it.getString(0), it.getString(1), mailbox = it.optBoolean(2, true)) }
    }

    private fun isKeysReport(row: SyncOutboxEntity): Boolean = (SyncWire.parseItem(row.item) as? SyncItem.Other)?.t == LinkItems.DEVICE_KEYS

    /** What one frame may carry at Maximum: the items of one chat, or the linking items of one root, or the rest. */
    private data class Scope(val conversation: String?, val key: String)

    private fun scopeOf(row: SyncOutboxEntity): Scope {
        val conv = when (val item = SyncWire.parseItem(row.item)) {
            is SyncItem.Sent -> item.conv
            is SyncItem.Recv -> item.conv
            is SyncItem.Read -> item.conv
            is SyncItem.Conv -> item.conv
            is SyncItem.LocalDelete -> item.conv
            else -> null
        }
        if (conv != null) return Scope(conv, "conv:$conv")
        val root = try {
            JSONObject(row.item).optString("root").ifBlank { null } ?: JSONObject(row.item).optJSONArray("lists")?.optJSONObject(0)?.optString("root")?.ifBlank { null }
        } catch (e: JSONException) {
            null
        }
        return Scope(null, "root:$root")
    }

    /** At Maximum a `lists` item is cut into one per root, so no frame names two chats. */
    private fun pieces(item: SyncItem): List<SyncItem> {
        if (!routes.perConversation() || item !is SyncItem.Other || item.t != LinkItems.LISTS) return listOf(item)
        val lists = LinkItems.parseLists(item) ?: return listOf(item)
        if (lists.lists.size < 2) return listOf(item)
        return lists.lists.map { list -> LinkItems.lists(OwnLists(listOf(list), lists.spares.filter { it.root == list.root })) }
    }

    private fun batches(rows: List<SyncOutboxEntity>): List<List<SyncOutboxEntity>> {
        val batches = mutableListOf<MutableList<SyncOutboxEntity>>()
        var size = 0
        for (row in rows) {
            if (batches.isEmpty() || size + row.item.length > BATCH_BYTES || batches.last().size >= SyncWire.MAX_ITEMS) {
                batches += mutableListOf<SyncOutboxEntity>()
                size = 0
            }
            batches.last() += row
            size += row.item.length
        }
        return batches
    }

    /**
     * Queues [item] for every device of [which] that may take it from us; true when a row was written. A `read` takes the
     * place of the one still queued for its chat when it is later, and a `settings` item takes the place of the
     * queued one with the name or level it does not carry itself.
     */
    private suspend fun enqueue(item: SyncItem, via: Map<String, Via> = emptyMap(), which: (OwnDeviceEntity) -> Boolean = { true }): Boolean {
        val devices = dao.ownDevices()
        if (devices.isEmpty()) return false
        val main = directory.isMain()
        var queued = false
        for (device in devices) {
            if (!SyncRules.mayTravel(item.t, senderIsMain = main, receiverIsMain = device.main) || !which(device)) continue
            val waiting = waitingLike(device.id, item)
            val next = when {
                waiting == null -> item
                item is SyncItem.Read && (waiting.second as SyncItem.Read).until >= item.until -> continue
                item is SyncItem.Settings -> (waiting.second as SyncItem.Settings).let { before -> SyncItem.Settings(item.rev, item.name ?: before.name, item.level ?: before.level) }
                else -> item
            }
            val json = SyncWire.encode(next).also { encoded -> via[device.id]?.let { encoded.put(VIA, org.json.JSONArray(listOf(it.ours, it.theirs, it.mailbox))) } }.toString()
            if (waiting == null && dao.countSyncItem(device.id, json) > 0) continue
            waiting?.let { dao.removeSyncItem(it.first) }
            dao.enqueueSync(SyncOutboxEntity(ownDeviceId = device.id, item = json, queuedAt = clock()))
            queued = true
        }
        return queued
    }

    /** The row, and its item, that [item] replaces in the queue of [ownDeviceId]: the `read` of the same chat or the `settings`; null for any other item. */
    private suspend fun waitingLike(ownDeviceId: String, item: SyncItem): Pair<Long, SyncItem>? {
        if (item !is SyncItem.Read && item !is SyncItem.Settings) return null
        for (row in dao.syncItemsOf(ownDeviceId)) {
            val queued = SyncWire.parseItem(row.item) ?: continue
            if (item is SyncItem.Read && queued is SyncItem.Read && queued.conv == item.conv) return row.id to queued
            if (item is SyncItem.Settings && queued is SyncItem.Settings) return row.id to queued
        }
        return null
    }

    /** A rev above the one this device last took or sent for [scope], and above the clock, so a change made later wins on every device. */
    private suspend fun nextRev(scope: String): Long = revLock.withLock {
        val now = clock()
        val rev = maxOf(now, Revisions.held(dao.revOf(scope) ?: 0L, now) + 1)
        dao.putRev(SyncRevEntity(scope, rev))
        rev
    }

    private fun innerOf(envelope: String, createdAt: Long): String? = try {
        val json = JSONObject(envelope)
        JSONObject()
            .put("id", json.getString("id"))
            .put("type", json.getString("type"))
            .put("body", json.get("body").toString())
            .put("created_time", if (json.has("created_time")) json.getLong("created_time") else createdAt)
            .toString()
    } catch (e: JSONException) {
        Logger.d(TAG, "A sent document could not be synced")
        null
    }

    companion object {
        /** How long a link that comes up is taken for the one the person had dialled; over Tor that takes a while. */
        const val PERSON_DIAL_MS = 2 * 60_000L

        /** Kept with a queued row and never sent: the mailboxes it leaves between, once its chat is gone. */
        private const val VIA = "via"

        /** How long a copy of a message waits for a device that does not take it. */
        private const val COPY_MAX_AGE_MS = 30L * 24 * 60 * 60 * 1000

        const val CONV_SCOPE = "conv:"
        const val SETTINGS_SCOPE = "settings"
        const val CONTACT_SCOPE = "contact:"
        const val CONTACT_SEEDED = "contact-seeded"

        /** Marks a chat the computers were told of while it waited for the other person. */
        const val WAITING_SCOPE = "contact-waiting:"

        /** The platform a computer names itself by. */
        private const val COMPUTER = "desktop"
        const val FLUSH_DEBOUNCE_MS = 2_000L

        /** How long a leave waits for the other devices to be told of it first. */
        const val LEAVE_WAIT_MS = 5_000L
        private const val BATCH_BYTES = 32 * 1024
        private const val TAG = "SYNC_FLOW"
    }
}

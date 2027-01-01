package com.nyx.nyxchat.data.sync

import com.nyx.nyxchat.data.devices.DeviceDirectory
import com.nyx.nyxchat.data.devices.mayBeTold
import com.nyx.nyxchat.data.local.database.dao.DeviceDao
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.data.local.database.entity.SyncOutboxEntity
import com.nyx.nyxchat.data.local.database.entity.SyncRevEntity
import com.nyx.nyxchat.data.tor.MediatorRouteStore
import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.control.ChatDeleteCodec
import com.nyx.nyxchat.domain.control.ChatTimerCodec
import com.nyx.nyxchat.domain.control.ControlWire
import com.nyx.nyxchat.domain.control.MessageDeleteCodec
import com.nyx.nyxchat.domain.control.MessageEditCodec
import com.nyx.nyxchat.domain.control.PinCodec
import com.nyx.nyxchat.domain.control.ReactionCodec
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
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.whistle.ChatSpacing
import com.nyx.nyxchat.domain.whistle.MailboxHold
import com.nyx.nyxchat.domain.whistle.MailboxReach
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONException
import org.json.JSONObject
import java.security.SecureRandom
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.random.Random
import kotlin.random.asKotlinRandom

/**
 * What is queued under it came of a move. At Maximum it leaves as a report does, on a link-up the sweep dialled and not on one a wake
 * caused, so that no frame of the link pair follows the move ([SyncOutbox]).
 */
internal object QueuedAtMove : CoroutineContext.Element, CoroutineContext.Key<QueuedAtMove> {
    override val key: CoroutineContext.Key<*> get() = this
}

/** The chats this device made since it was paired, as `contact` rows. */
interface ContactSource {
    /** The ids of the chats of ours, or of [only] when it is one of them. Reads no rows of the chats. */
    suspend fun chats(only: String?): List<String>

    /** [chats] for the direct chats whose other person has not answered yet. */
    suspend fun waiting(only: String?): List<String> = emptyList()

    /** The rows of the chat [conversation], or null when it has none. */
    suspend fun rows(conversation: String): ContactRow?

    /**
     * Files the chats of [items] this device does not have yet, and changes one it has where the item comes [fromMain]. The ids of the
     * chats that are open here by it, which need a DID of this device: not of one that waits for the other person.
     */
    suspend fun file(items: List<ContactRow>, fromMain: Boolean): List<String>

    object None : ContactSource {
        override suspend fun chats(only: String?): List<String> = emptyList()

        override suspend fun rows(conversation: String): ContactRow? = null

        override suspend fun file(items: List<ContactRow>, fromMain: Boolean): List<String> = emptyList()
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
    private val dials: PairDials = PairDials(),
    private val random: Random = SecureRandom().asKotlinRandom(),
    private val torInUse: () -> Boolean = { false },
    private val levelGuessed: () -> Boolean = { false },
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
        dials: PairDials,
        level: MediatorRouteStore,
    ) : this(dao, directory, store, wire, routes, mainReplaced, contacts, scope, { progress.step.value.underway }, mailboxes, spacing, dials, torInUse = level::isTor, levelGuessed = level::isLevelGuessed, clock = clock::nowMillis)

    private val passLock = Mutex()

    /**
     * Held from the read of what an item under a rev says to the replacement of the queued one: of two changes made at once, the
     * later one then has the higher rev and stays. A name taken from another device is written under it too ([takeName]).
     */
    private val revLock = Mutex()

    @Volatile private var soonJob: Job? = null

    override suspend fun sent(conversationId: String, envelope: String, createdAt: Long, sentAt: Long?) = guarded {
        val inner = innerOf(envelope, createdAt) ?: return@guarded
        val note = store.isNote(conversationId)
        val conv = if (note) Conversation.NOTE_TO_SELF_SYNC_ID else conversationId
        // A chat the other device does not know yet goes ahead of its first message; the note is every device's own
        if (!note) announceContacts(conversationId)
        // The item is kept; the send does not wait for the pass lock, which a hand-over of many frames holds
        if (enqueue(SyncItem.Sent(conv, inner, sentAt))) behind { if (note) passNote() else passChat(conv) }
    }

    /** Runs [passes] after the caller, with the reach it has. */
    private suspend fun behind(passes: suspend () -> Unit) {
        if (scope == null) passes() else scope.launch(MailboxReach.current() ?: EmptyCoroutineContext) { guarded(passes) }
    }

    /**
     * A note to self goes on the link pair of every other device. At Maximum those are mailboxes of their own, so the devices
     * after the first follow it a gap apart ([ChatSpacing]).
     */
    private suspend fun passNote() {
        val devices = dao.ownDevices()
        if (!routes.perConversation() || devices.size < 2) return passChat(Conversation.NOTE_TO_SELF_SYNC_ID)
        val frame = Trigger.Frame(Conversation.NOTE_TO_SELF_SYNC_ID, dial = false)
        pass(frame, only = devices.first().id)
        for (device in devices.drop(1)) {
            spacing.next()
            pass(frame, only = device.id)
        }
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

    override suspend fun leaving(groupId: String, erase: Boolean, heard: HeardAction?, successor: String?) = guarded {
        if (!routes.perConversation()) return@guarded
        // One queued by a leave that was cut off is replaced
        dropLeavesOf(groupId)
        // The person's own leave, which closes the mailbox behind it: its link is dialled. One that does not go stays with
        // its mailboxes ([VIA]), which live until it went
        if (queueLeave(groupId, erase, heard, viaFor(groupId), successor)) withTimeoutOrNull(LEAVE_WAIT_MS) { pass(Trigger.Frame(groupId, dial = true)) }
    }

    private suspend fun queueLeave(groupId: String, erase: Boolean, heard: HeardAction?, via: Map<String, Via> = emptyMap(), successor: String? = null): Boolean {
        if (heard != null && !directory.isMain()) return false
        return enqueue(act(groupId, DidCommTypes.GROUP_LEAVE, JSONObject().put("group_id", groupId).put("erase", erase), heard), via, successor = successor)
    }

    override suspend fun actSent(conversationId: String) = guarded {
        withTimeoutOrNull(LEAVE_WAIT_MS) { pass(Trigger.Frame(conversationId, dial = true)) }
        Unit
    }

    /** Drops the queued leaves of [groupId] that [which] names. */
    private suspend fun dropLeavesOf(groupId: String, which: (SyncOutboxEntity) -> Boolean = { true }) {
        for ((row, item) in leaveRows()) if (item.conv == groupId && which(row)) dao.removeSyncItem(row.id)
    }

    override suspend fun queuedLeaves(): List<QueuedLeave> = leaveRows().map { (row, item) ->
        val inner = JSONObject(item.inner)
        val body = JSONObject(inner.getString("body"))
        QueuedLeave(item.conv, erase = body.optBoolean("erase"), at = inner.getLong("created_time"), successor = JSONObject(row.item).optString(KEPT_SUCCESSOR).ifEmpty { null })
    }.distinct()

    private suspend fun leaveRows(): List<Pair<SyncOutboxEntity, SyncItem.Sent>> = dao.queuedSyncLeaves().mapNotNull { row ->
        (SyncWire.parseItem(row.item) as? SyncItem.Sent)?.let { row to it }
    }

    override suspend fun chatMade() = soon { if (routes.perConversation()) guarded { announceContacts(null) } else flush() }

    override suspend fun chatEnded(conversationId: String, moved: Boolean) = guarded {
        if (!directory.isMain()) return@guarded
        val waited = dao.revOf("$WAITING_SCOPE$conversationId") != null
        val active = dao.revOf("$CONTACT_SCOPE$conversationId") != null
        val unsent = dao.removeContactItemOf(conversationId) > 0
        dao.dropRev("$WAITING_SCOPE$conversationId")
        dao.dropRev("$CONTACT_SCOPE$conversationId")
        val goes = if (active) !moved else waited || unsent
        if (!goes) return@guarded
        val computers = dao.ownDevices().filter { it.platform == COMPUTER }
        // A chat nobody answered has no mailbox to a device of ours, so what ends it goes the way that told of it
        val linkPairs = computers.associate { it.id to Via(it.linkOurDid, it.linkPeerDid, mailbox = mailboxes.holds(it.linkOurDid)) }
        if (enqueue(act(conversationId, ChatDeleteCodec.TYPE_CHAT_DELETE, JSONObject()), linkPairs, computers)) flushSoon()
    }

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
     * A message of a sender that did not fan it out to the linked devices [to], relayed by the main device ([StaleListRelay]).
     * [tookAway] says that a relayed delete removed something here. Fails when it cannot be queued: the message is
     * acknowledged after this.
     */
    suspend fun relay(conversationId: String, from: String, receivedAt: Long, inner: String, to: List<OwnDeviceEntity>, tookAway: Boolean = false) {
        // Behind an inbound frame, so it only waits: it leaves behind the next user frame of the chat or at a connect
        announceContacts(conversationId)
        if (enqueue(SyncItem.Recv(conversationId, from, receivedAt, inner), targets = to, tookAway = tookAway)) flushSoon()
    }

    /**
     * The main device is the hub of an account with several linked devices, which have no pair with each other. [item], which
     * the linked device [from] sent, is applied by [apply], and what that returns is queued for the other linked ones, with
     * nothing for [from]. Nothing is sent for it here, so no frame answers the one that brought it: it leaves behind a frame of
     * ours or at a connection, as anything owed does. Removals, leaves and the words of a ring have paths of their own.
     * Fails when it cannot be queued, and the frame then runs again.
     */
    suspend fun passOn(from: String, item: SyncItem, apply: suspend () -> SyncItem?) {
        val others = dao.ownDevices().filter { it.id != from }
        if (others.isEmpty()) {
            apply()
            return
        }
        if (item is SyncItem.Sent && SyncWire.typeOf(item) == ChatDeleteCodec.TYPE_CHAT_DELETE && store.ourDid(item.conv) != null) {
            // Queued before the erase: a lock or a kill between the two would lose it, as the frame that runs again finds no chat.
            // The mailboxes are read now too: nothing names them once the chat is gone
            enqueue(item, if (routes.perConversation()) viaFor(item.conv) else emptyMap(), targets = others, relayed = true)
            apply()
            return
        }
        val applied = apply() ?: return
        if (SyncWire.typeOf(applied) in OWN_PATHS) return
        chatOf(applied)?.takeIf { it != Conversation.NOTE_TO_SELF_SYNC_ID }?.let { announceContacts(it) }
        enqueue(applied, targets = others, relayed = true)
    }

    /** This id, or else that of the chat [item] is about, null for an item of no chat. */
    private fun String?.orChatOf(item: SyncItem): String? = this ?: chatOf(item)

    private fun chatOf(item: SyncItem): String? = when (item) {
        is SyncItem.Sent -> item.conv
        is SyncItem.Read -> item.conv
        is SyncItem.Conv -> item.conv
        is SyncItem.LocalDelete -> item.conv
        is SyncItem.Picture -> item.conv
        else -> null
    }

    /** The chat was read up to [until]; a read still queued for it becomes one with this. Waits for a frame to leave behind. */
    override suspend fun read(conversationId: String, until: Long, wireIds: List<String>) = guarded {
        if (enqueue(SyncWire.read(syncIdOf(conversationId), until, wireIds))) flushSoon()
    }

    /** The mute, pin, archive, block or nickname of each of [conversationIds] changed: its state goes out under a higher rev. */
    override suspend fun conversationsChanged(conversationIds: List<String>, unread: Boolean?, shareAvatar: Boolean?) = guarded {
        for (id in conversationIds) {
            if (dao.ownDevices().isEmpty()) return@guarded
            val conv = syncIdOf(id)
            val queued = revLock.withLock {
                val state = store.conversationState(id) ?: return@withLock false
                // Each of the two goes with the act alone: one a later change repeated would undo what was chosen on the other device
                enqueue(SyncItem.Conv(conv, nextRev("$CONV_SCOPE$conv"), state.muteUntil, state.pinned, state.archived, state.blocked, state.nickname, shareAvatar.takeIf { it == false }, unread))
            }
            if (queued) flushSoon()
        }
    }

    override suspend fun pictureChanged(conversationId: String?) = guarded {
        if (dao.ownDevices().isEmpty()) return@guarded
        conversationId?.let { announceContacts(it) }
        val queued = revLock.withLock {
            val picture = store.pictureOf(conversationId) ?: return@withLock false
            val scope = "$PICTURE_SCOPE${conversationId.orEmpty()}"
            // Above the picture's own revision, which the other devices hold as theirs
            val rev = maxOf(nextRev(scope), picture.rev)
            dao.putRev(SyncRevEntity(scope, rev))
            enqueue(SyncItem.Picture(conversationId, rev, picture.jpeg))
        }
        if (queued) flushSoon()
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
    suspend fun queueByPerson(item: SyncItem): Boolean = keeping { kept ->
        val queued = queueAll(item)
        kept()
        if (queued) linking(Trigger.Person(null))
    }

    /**
     * The queued reports of the DID [did] are what the person asked for: whatever their time was, they leave with the next pass that takes
     * the items of no chat to a pair a report may go on, and move no gap. False when none is queued.
     */
    suspend fun releaseReports(did: String): Boolean {
        var released = false
        val now = clock()
        for (device in dao.ownDevices()) {
            for (row in dao.syncItemsOfNoChat(device.id).filter(::isKeysReport)) {
                val item = JSONObject(row.item)
                if (item.optString("did") != did) continue
                dao.rewriteSyncItem(row.id, stamped(item, now).put(ASKED, true).toString())
                released = true
            }
        }
        return released
    }

    /** Sends what the person asked for: at Maximum it may dial a link pair that is a mailbox. */
    suspend fun sendAsked() = guarded { linking(Trigger.Person(null)) }

    private suspend fun queueAll(item: SyncItem): Boolean {
        var queued = false
        for (piece in pieces(item)) if (enqueue(piece)) queued = true
        return queued
    }

    /** [items], in order, owed to the one device [ownDeviceId] only, and sent now: the snapshot of a new device is for it alone. */
    suspend fun queueFor(ownDeviceId: String, items: List<SyncItem>): Boolean = keeping { kept ->
        queueQuietFor(ownDeviceId, items)
        kept()
        flushLinking()
    }

    /** [queueFor] for what the person just asked for: at Maximum it may dial that device's link pair when it is a mailbox. [onQueued] runs before the send. */
    suspend fun queueForByPerson(ownDeviceId: String, items: List<SyncItem>, onQueued: () -> Unit = {}): Boolean = byPerson(ownDeviceId, items, onQueued, only = null)

    /** [queueForByPerson] where at Maximum no other device's pair is written: a device being removed is told at once, and nothing goes to the others behind it. */
    suspend fun queueForAlone(ownDeviceId: String, items: List<SyncItem>): Boolean = byPerson(ownDeviceId, items, {}, only = ownDeviceId.takeIf { routes.perConversation() })

    /** [queueFor] that sends nothing now: the items leave behind a user frame or at a connect. */
    suspend fun queueForLater(ownDeviceId: String, items: List<SyncItem>): Boolean = keeping { kept ->
        queueQuietFor(ownDeviceId, items)
        kept()
    }

    private suspend fun byPerson(ownDeviceId: String, items: List<SyncItem>, onQueued: () -> Unit, only: String?): Boolean = keeping { kept ->
        queueQuietFor(ownDeviceId, items)
        kept()
        snapshot?.takeIf { it.ownDeviceId == ownDeviceId }?.let {
            queueQuietFor(ownDeviceId, it.close().mapNotNull { conv -> contacts.rows(conv) }.map { row -> LinkItems.contact(listOf(row)) })
            dao.moveChatItemsBehind(ownDeviceId)
            snapshot = null
        }
        onQueued()
        linking(Trigger.Person(ownDeviceId), only)
    }

    /**
     * The snapshot of [ownDeviceId] is about to be read. The chats there are now are in it; one made from here on goes to that device behind
     * the snapshot, which is filed only on a device that has no chat yet, and what is said in any chat goes behind both.
     */
    suspend fun snapshotBegins(ownDeviceId: String) = guarded {
        val begun = Snapshot(ownDeviceId)
        snapshot = begun
        announceContacts(null)
        begun.forget()
    }

    /** The snapshot being made for [ownDeviceId], with the chats made meanwhile. */
    private class Snapshot(val ownDeviceId: String) {
        private val made = LinkedHashSet<String>()
        private var closed = false

        /** False once [close] was called: the chat then needs an item of its own. */
        @Synchronized
        fun keep(conversation: String): Boolean {
            if (!closed) made += conversation
            return !closed
        }

        @Synchronized
        fun forget() = made.clear()

        @Synchronized
        fun close(): List<String> {
            closed = true
            return made.toList()
        }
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
            if (dao.countSyncItem(device.id, json) == 0) insert(device.id, item, json)
        }
    }

    /** Whether every item owed to [ownDeviceId] over the link pair has been taken by the mediator. */
    suspend fun nothingOwedTo(ownDeviceId: String): Boolean = owedOnPair(ownDeviceId).isEmpty()

    /** How many items are still owed to [ownDeviceId] over the link pair. */
    suspend fun owedTo(ownDeviceId: String): Int = owedOnPair(ownDeviceId).size

    /**
     * What a sign-out or a level change still waits for. At Maximum a chat's items wait for that chat's mailbox, which a new device may
     * not have yet: they are no sign the link pair is stuck. Nor is a report that keeps the rules, which has hours to wait.
     */
    private suspend fun owedOnPair(ownDeviceId: String): List<SyncOutboxEntity> {
        val perChat = routes.perConversation()
        val rows = if (!perChat) dao.syncItemsOf(ownDeviceId) else dao.syncItemsOfNoChat(ownDeviceId) + dao.syncItemsIn(ownDeviceId, Conversation.NOTE_TO_SELF_SYNC_ID)
        return rows.filterNot { isKeysReport(it) && (perChat || JSONObject(it.item).has(NOT_BEFORE)) }
    }

    /**
     * Another device named the account [name]. It is stored, and a `settings` item still queued with another name takes it, which
     * would otherwise take it back under the rev of an answer. Under [revLock], so a change of ours that is late queues this name.
     */
    suspend fun takeName(name: String, rev: Long?): Boolean = revLock.withLock {
        if (!store.setDisplayName(name, rev)) return@withLock false
        val revNow = store.nameRev()
        for (device in dao.ownDevices()) {
            for (row in dao.syncItemsOf(device.id)) {
                val queued = SyncWire.parseItem(row.item) as? SyncItem.Settings ?: continue
                if (queued.name == null || queued.name == name) continue
                // In place: what is kept with the row stays
                dao.rewriteSyncItem(row.id, JSONObject(row.item).put("name", name).putOpt("name_rev", revNow).toString())
            }
        }
        true
    }

    /**
     * The account's name or level changed on this device; what a queued item of the account's settings still holds stays in the one
     * that leaves. [name] and [level] say what changed: what goes out is what is in force, so a caller that is late queues nothing older.
     */
    override suspend fun settingsChanged(name: String?, level: String?): Long? = queueSettings(name, level, ::nextRev)

    override suspend fun levelByItself(level: String): Long? = queueSettings(null, level, ::followingRev)

    override suspend fun toldLevel(): String? = dao.revOf(TOLD_LEVEL_SCOPE)?.let { PrivacyLevel.entries.getOrNull(it.toInt()) }?.name?.lowercase(Locale.ROOT)

    /**
     * The account's name and level, queued once more for [ownDeviceId] alone, for one that lost the item that told them. The rev is the
     * one already held, so a device that has both sees no change, and only what that rev can stand for goes: the name where it says when
     * it was chosen, as one without that overwrites a rename still on its way here, and the level as it was told, while it is the one
     * in force and no guess. With neither to tell, and with nothing ever told, the item still goes: one linked earlier learns from it
     * what every item of a main device says ([SyncItem.Settings.holdsUnmoved]). Nothing is sent here.
     */
    suspend fun queueSettingsAgain(ownDeviceId: String) {
        val device = dao.ownDeviceById(ownDeviceId) ?: return
        revLock.withLock {
            // With none held, nothing was ever told, and an item under 0 changes neither
            val rev = dao.revOf(SETTINGS_SCOPE)
            val nameRev = rev?.let { store.nameRev() }
            val name = nameRev?.let { store.displayName() }
            // A guess reads as Maximum, and a linked device told so stays there. A level changed with no device to tell is not the one told
            val level = rev?.let { toldLevel() }?.takeIf { !levelGuessed() && it == store.levelInForce() }
            enqueue(SyncItem.Settings(rev ?: 0, name, level, name?.let { nameRev }), targets = listOf(device))
        }
    }

    private suspend fun queueSettings(name: String?, level: String?, revFor: suspend (String) -> Long): Long? {
        var queued: Long? = null
        guarded {
            if (name == null && level == null || dao.ownDevices().isEmpty()) return@guarded
            revLock.withLock {
                val rev = revFor(SETTINGS_SCOPE)
                val nameNow = name?.let { store.displayName() ?: it }
                val levelNow = level?.let { store.levelInForce() ?: it }
                if (!enqueue(SyncItem.Settings(rev, nameNow, levelNow, nameNow?.let { store.nameRev() }))) return@guarded
                queued = rev
                // The ordinal of the level, in the column of a rev: what [toldLevel] answers from
                PrivacyLevel.entries.firstOrNull { it.name.equals(levelNow, ignoreCase = true) }?.let { dao.putRev(SyncRevEntity(TOLD_LEVEL_SCOPE, it.ordinal.toLong())) }
            }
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

    /** [queueQuiet] of an item about our root [root], for the devices that may be told of it ([mayBeTold]). */
    suspend fun queueQuietAbout(root: String, item: SyncItem) {
        val targets = dao.ownDevices().filter { mayBeToldOf(it, root) }
        for (piece in pieces(item)) enqueue(piece, targets = targets)
    }

    private suspend fun mayBeToldOf(device: OwnDeviceEntity, root: String?) = root == null || mayBeTold(device, root, routes.perConversation(), mailboxes::isMailbox)

    /**
     * A user frame that is not a send went out. With one link pair every owed item may leave behind it; at Maximum it belongs to one
     * chat the outbox does not know here, so nothing leaves and the items wait for a send of their chat or a connect.
     */
    override suspend fun userFrame() {
        if (!routes.perConversation()) flush()
    }

    override suspend fun fromMailbox(did: String, queuedBy: Long, reports: Boolean) = guarded {
        pass(Trigger.LinkUp(did, queuedBy, mayReport = reports))
    }

    override suspend fun sessionReady(ourDid: String, peerDid: String) = guarded {
        if (!routes.perConversation()) return@guarded
        // A device of ours has just made a session on a chat's mailbox: what waited for it may leave on that mailbox alone
        if (dao.ownDevices().none { device -> dao.devicesOfOwn(device.id).any { it.deviceDid == peerDid } }) return@guarded
        pass(Trigger.LinkUp(ourDid, clock(), mayReport = false))
    }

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

    private suspend fun linking(trigger: Trigger, only: String? = null) {
        announceContacts(null)
        pass(trigger, only)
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

        /**
         * The link of our mailbox [did] came up: what was queued by [queuedBy] and goes out from it, and with [mayReport] a report of this
         * device's keys as well ([PairDials]).
         */
        class LinkUp(val did: String, val queuedBy: Long, val mayReport: Boolean) : Trigger {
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
                // No word of a ring leaves while Tor is in use. Where the drop fails, nothing does
                if (torInUse()) dao.removeCallWords()
                dao.removeSyncCopiesBefore(clock() - COPY_MAX_AGE_MS)
                dao.removeRelayedBefore(clock() - COPY_MAX_AGE_MS)
                dao.removeRunOutRelayed(clock(), ChatTimerCodec.MIN_SECS)
                dao.removeSyncStateOfGoneChatsBefore(clock() - COPY_MAX_AGE_MS)
                dao.removeMarksOfGoneChats()
                dao.removeRingKeyTimesOfGoneChats()
                dao.removeMovedRootsOfGoneChats()
                dao.removeMailboxWaitsOfGoneDids()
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
            val root = store.ourDid(conv)
            enqueue(LinkItems.contact(listOf(row)), targets = dao.ownDevices().filter { which(it) && mayBeToldOf(it, root) && !comesWithSnapshot(it, conv) })
        }
        dao.putRev(SyncRevEntity(scope, 1))
    }

    /** Whether [conv] needs no item for [device] now: the snapshot still to be made carries it, or it follows the one being made. */
    private fun comesWithSnapshot(device: OwnDeviceEntity, conv: String): Boolean = snapshot?.takeIf { it.ownDeviceId == device.id }?.keep(conv) ?: isUnanswered(device)

    /** Whether the snapshot of [device] is not queued yet. What is said in a chat waits for it: the device drops an item of a chat it does not have. */
    private fun awaitsSnapshot(device: OwnDeviceEntity): Boolean = snapshot?.ownDeviceId == device.id || isUnanswered(device)

    /** A device has no name until it has answered the link, and its snapshot is made after that. */
    private fun isUnanswered(device: OwnDeviceEntity): Boolean = !device.main && device.name.isBlank()

    /** [guarded] for a [block] that queues first: false when it failed before it said the items are kept. */
    private suspend fun keeping(block: suspend (kept: () -> Unit) -> Unit): Boolean {
        var stored = false
        guarded { block { stored = true } }
        return stored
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
        val awaitsSnapshot = awaitsSnapshot(device)
        if (!routes.perConversation()) {
            if (trigger is Trigger.LinkUp) return true
            var queued = if (awaitsSnapshot) dao.syncItemsOfNoChat(device.id) else dao.syncItemsOf(device.id)
            // A pair still bound as a mailbox makes a pass behind a frame it brought: what was passed on waits, so that frame gets no echo
            if (from != null) queued = queued.filterNot { JSONObject(it.item).has(RELAYED) }
            val reports = reportsOf(device, trigger, queued)
            return sendRows(queued.filterNot { it.id in reports.waiting }, device.linkOurDid, device.linkPeerDid, report = reports.leaving)
        }
        // Read once, and only when a chat has no mailboxes of its own any more
        var kept: Map<String, Via>? = null
        val reports = reportsOf(device, trigger, dao.syncItemsOfNoChat(device.id).filterNot { droppedAsPlain(it) })
        for (waiting in waitingOn(device.id)) {
            val conversation = waiting.conversation
            if (conversation != null && awaitsSnapshot) continue
            // The note is no chat's mailbox: its items go on the link pair, behind a frame of their own
            val linkPair = device.linkOurDid to device.linkPeerDid
            val named = if (conversation == null || conversation == Conversation.NOTE_TO_SELF_SYNC_ID) linkPair else routes.pairOf(device, conversation)
            val via = if (named != null || conversation == null) null else (kept ?: keptRoutes(device.id).also { kept = it })[conversation]
            if (conversation != null && via != null && via.mailbox && !mailboxes.holds(via.ours)) {
                // The mailbox the row was to leave from is gone for good, and no other carries a chat's item
                dao.removeSyncItemsIn(device.id, conversation)
                continue
            }
            // With no mailboxes yet, the chat's items wait for them
            val pair = named ?: via?.let { it.ours to it.theirs } ?: continue
            if (conversation != null && pair == linkPair && dao.waitingSyncItem(device.id, LinkItems.SNAPSHOT, "") != null) continue
            // The end of a chat with no mailbox goes on the link pair, at the turns of an item of no chat
            val turn = conversation.takeUnless { via != null && pair == linkPair }
            val held = mailboxes.holds(pair.first)
            // Nothing on the main connection behind a frame of a mailbox, which would tie the two in time
            if (!held && (from != null || !trigger.takes(turn))) continue
            val dial = if (held) heldDial(trigger, device, turn, pair.first) ?: continue else true
            // A note to self dials the pair too, which is the person's doing as much as an ask of linking. A link that is up is not
            // dialled, and a mark left for it would be read at a later link-up
            if (held && dial && !mailboxes.goesNow(pair.first)) dials.forPerson(pair.first)
            var rows = (waiting.rows ?: dao.syncItemsIn(device.id, checkNotNull(conversation))).filterNot { it.id in reports.waiting || awaitsSweep(it, trigger) }
            // A report whose own time has come goes also when the clock was set back since it was queued
            if (held && trigger is Trigger.LinkUp) rows = rows.filter { it.queuedAt <= trigger.queuedBy || it.id == reports.leaving }
            // A held mailbox that is down holds its own items only
            if (!sendRows(rows, pair.first, pair.second, dial, reports.leaving) && !held) return false
        }
        return true
    }

    /**
     * What goes in frames of its own for one device, oldest first: a chat, whose [rows] are read once it is known that they
     * may go, or the rows of one root among those of no chat.
     */
    private class Waiting(val conversation: String?, val oldest: Long, val rows: List<SyncOutboxEntity>?)

    private suspend fun waitingOn(ownDeviceId: String): List<Waiting> {
        val chats = dao.waitingChats(ownDeviceId).map { Waiting(it.conv, it.oldest, rows = null) }
        val others = dao.syncItemsOfNoChat(ownDeviceId).groupBy(::rootOf).values.map { Waiting(null, it.first().id, it) }
        return (chats + others).sortedBy { it.oldest }
    }

    private suspend fun keptRoutes(ownDeviceId: String): Map<String, Via> = dao.keptRouteRows(ownDeviceId).mapNotNull { row ->
        val item = JSONObject(row.item)
        item.optJSONArray(VIA)?.let { item.optString("conv") to Via(it.getString(0), it.getString(1), mailbox = it.optBoolean(2, true)) }
    }.toMap()

    /** The reports of one pass: the one that may leave in it, and the rows of those that wait. */
    private class Reports(val leaving: Long?, val waiting: Set<Long>)

    /**
     * Which of the reports of this device's keys among [queued] a pass of [trigger] takes. A report names a mailbox just made, so it has a
     * time of its own ([stampOf]), at most one leaves, picked at random among those that are due, and the next one for the pair of
     * [device] waits some hours. One that keeps no rules is left to the pass as any other item.
     */
    private suspend fun reportsOf(device: OwnDeviceEntity, trigger: Trigger, queued: List<SyncOutboxEntity>): Reports {
        // What the person asked for waits for no time, only for a pair a report may go on
        val goes = mayReportTo(device)
        val ruled = queued.filter(::isKeysReport).filterNot { goes && isAsked(it) }.mapNotNull { row -> stampOf(row)?.let { row.id to it } }
        if (ruled.isEmpty()) return Reports(null, emptySet())
        val now = (trigger as? Trigger.LinkUp)?.queuedBy ?: clock()
        val leaving = if (mayReportTo(device) && pairIsFree(device.linkOurDid, now)) {
            // Days late is counted from when the report could go: its own time, or the end of the gap after the last one
            val freed = dao.revOf("$REPORT_GAP_SCOPE${device.linkOurDid}") ?: 0L
            ruled.filter { (_, stamp) -> stamp.release <= now && carriesReports(trigger, late = maxOf(stamp.release, freed) + stamp.days <= now) }.randomOrNull(random)?.first
        } else {
            null
        }
        return Reports(leaving, ruled.mapTo(HashSet()) { it.first }.apply { remove(leaving) })
    }

    /**
     * At Maximum a report of a DID that is no mailbox, queued below it, does not leave: the main device would name that DID beside the
     * chat's mailbox. It goes with its DID, which the chat is asked for again. True when [row] was such a one.
     */
    private suspend fun droppedAsPlain(row: SyncOutboxEntity): Boolean {
        if (!isKeysReport(row)) return false
        val keys = (SyncWire.parseItem(row.item) as? SyncItem.Other)?.let(LinkItems::parseDeviceKeys) ?: return false
        if (keys.mailbox || mailboxes.isMailbox(keys.did)) return false
        dao.removeSyncItem(row.id)
        dao.deleteDevice(keys.did)
        return true
    }

    /** Whether [row], which a move queued ([QueuedAtMove]), still waits for a link-up the sweep dialled, as a report does. */
    private fun awaitsSweep(row: SyncOutboxEntity, trigger: Trigger): Boolean {
        if (SWEEP_BY !in row.item) return false
        val lateAt = JSONObject(row.item).optLong(SWEEP_BY)
        return lateAt != 0L && !carriesReports(trigger, late = lateAt <= clock())
    }

    private fun isAsked(row: SyncOutboxEntity): Boolean = ASKED in row.item && JSONObject(row.item).optBoolean(ASKED)

    /** When a report under the rules may leave, and for how long after it could go it waits for a link-up of the sweep. */
    private class Stamp(val release: Long, val days: Long)

    /**
     * The times of the report [row], drawn once and kept with it: it may leave from 3 to 24 hours after it was queued, and is late 3 to 5
     * days after it could first go. Null for one that keeps no rules, a report queued below Maximum while the level is still below it.
     */
    private suspend fun stampOf(row: SyncOutboxEntity): Stamp? {
        val item = JSONObject(row.item)
        val kept = item.optLong(NOT_BEFORE)
        // Further ahead than any draw: the clock was ahead when it was drawn
        val stands = kept != 0L && kept - clock() <= REPORT_AFTER_MS + REPORT_SPREAD_MS
        if (stands && item.has(LATE_AFTER)) return Stamp(kept, item.getLong(LATE_AFTER))
        if (kept == 0L && !routes.perConversation()) return null
        val release = if (stands) kept else releaseFor(if (kept == 0L) row.queuedAt else clock())
        val stamped = stamped(item, release)
        dao.rewriteSyncItem(row.id, stamped.toString())
        return Stamp(release, stamped.getLong(LATE_AFTER))
    }

    private fun stamped(item: JSONObject, release: Long): JSONObject = item.put(NOT_BEFORE, release).put(LATE_AFTER, REPORT_LATE_MIN_MS + random.nextLong(REPORT_LATE_SPREAD_MS))

    /** At Maximum a report goes only on a link pair that is a mailbox: on any other it would go on the main connection. */
    private suspend fun mayReportTo(device: OwnDeviceEntity): Boolean = !routes.perConversation() || mailboxes.isMailbox(device.linkOurDid)

    private fun releaseFor(queuedAt: Long): Long = queuedAt + REPORT_AFTER_MS + random.nextLong(REPORT_SPREAD_MS)

    /** Whether the pair of [ourDid] has waited long enough since the last report that left on it. */
    private suspend fun pairIsFree(ourDid: String, now: Long): Boolean {
        val next = dao.revOf("$REPORT_GAP_SCOPE$ourDid") ?: return true
        if (next - clock() > REPORT_GAP_MIN_MS + REPORT_GAP_SPREAD_MS) {
            holdReports(ourDid)
            return false
        }
        return next <= now
    }

    /** A report left, or may have left, on the pair of [ourDid]: the next one waits from 6 to 18 hours. */
    private suspend fun holdReports(ourDid: String) = dao.putRev(SyncRevEntity("$REPORT_GAP_SCOPE$ourDid", clock() + REPORT_GAP_MIN_MS + random.nextLong(REPORT_GAP_SPREAD_MS)))

    /**
     * Whether a pass of [trigger] may take a report at all: it goes on a link-up the sweep dialled (on any link-up once it is [late]), or
     * with what a connection sends, and not with the items of linking a person's action or a request sends.
     */
    private fun carriesReports(trigger: Trigger, late: Boolean): Boolean = when (trigger) {
        is Trigger.Owed -> !trigger.linkingOnly
        is Trigger.LinkUp -> trigger.mayReport || late
        is Trigger.Frame, is Trigger.Caused, is Trigger.Person -> false
    }

    /** Whether a report of this device's keys has had its time and no other went to its pair too recently. */
    suspend fun reportDue(): Boolean = passLock.withLock {
        val now = clock()
        dao.ownDevices().any { device ->
            mayReportTo(device) &&
                pairIsFree(device.linkOurDid, now) &&
                dao.syncItemsOfNoChat(device.id).filter(::isKeysReport).any { row -> stampOf(row)?.let { it.release <= now } == true }
        }
    }

    /** [report] is the row of the report among [rows] that keeps the rules, if there is one. */
    private suspend fun sendRows(rows: List<SyncOutboxEntity>, ourDid: String, peerDid: String, dial: Boolean = true, report: Long? = null): Boolean {
        // A report under the rules is one that is stamped, or the one of them that leaves now, which this pass may only just have stamped
        val filled = rows.filter { isKeysReport(it) && (it.id == report || JSONObject(it.item).has(NOT_BEFORE)) }.mapTo(HashSet()) { it.id }
        for (batch in batches(rows, filled)) {
            val body = JSONObject().put("items", org.json.JSONArray(batch.map { wireItem(it, it.id in filled) }))
            val envelope = DeviceFrames.frameOf(SyncWire.TYPE, body.toString(), ourDid, peerDid)
            val result = wire.send(envelope, ourDid, peerDid, dial)
            if (batch.any { it.id == report } && result in MAY_HAVE_LEFT) holdReports(ourDid)
            when (result) {
                WireResult.ACKED, WireResult.REFUSED -> batch.forEach { dao.removeSyncItem(it.id) }
                WireResult.NO_SESSION, WireResult.UNCONFIRMED, WireResult.UNPAID -> return true
                WireResult.HELD -> return false
            }
        }
        return true
    }

    /** The item of [row] as it is sent: without what is kept with it here, and with [filled] as large as a full report. */
    private fun wireItem(row: SyncOutboxEntity, filled: Boolean): JSONObject {
        val item = JSONObject(row.item).apply { LOCAL_KEYS.forEach(::remove) }
        return if (filled) LinkItems.filled(item) else item
    }

    /** A report of this device's keys or of its closings, which names its DIDs. Every pass asks this of each row, so only a row that can be one is parsed. */
    private fun isKeysReport(row: SyncOutboxEntity): Boolean = (LinkItems.DEVICE_KEYS in row.item || LinkItems.CLOSINGS in row.item) &&
        (SyncWire.parseItem(row.item) as? SyncItem.Other)?.t.let { it == LinkItems.DEVICE_KEYS || it == LinkItems.CLOSINGS }

    /** The root an item of linking is about: at Maximum one frame carries the items of one root. */
    private fun rootOf(row: SyncOutboxEntity): String? = try {
        val item = JSONObject(row.item)
        item.optString("root").ifBlank { null } ?: item.optJSONArray("lists")?.optJSONObject(0)?.optString("root")?.ifBlank { null }
    } catch (e: JSONException) {
        null
    }

    /** At Maximum a `lists` item is cut into one per root, so no frame names two chats. */
    private fun pieces(item: SyncItem): List<SyncItem> {
        if (!routes.perConversation() || item !is SyncItem.Other || item.t != LinkItems.LISTS) return listOf(item)
        val lists = LinkItems.parseLists(item) ?: return listOf(item)
        if (lists.lists.size < 2) return listOf(item)
        return lists.lists.map { list -> LinkItems.lists(OwnLists(listOf(list), lists.spares.filter { it.root == list.root })) }
    }

    /** [filled] are the rows that leave as large as a full report. */
    private fun batches(rows: List<SyncOutboxEntity>, filled: Set<Long>): List<List<SyncOutboxEntity>> {
        val batches = mutableListOf<MutableList<SyncOutboxEntity>>()
        var size = 0
        for (row in rows) {
            val length = if (row.id in filled) maxOf(row.item.length, LinkItems.FULL_REPORT_BYTES) else row.item.length
            if (batches.isEmpty() || size + length > BATCH_BYTES || batches.last().size >= SyncWire.MAX_ITEMS) {
                batches += mutableListOf<SyncOutboxEntity>()
                size = 0
            }
            batches.last() += row
            size += length
        }
        return batches
    }

    /**
     * Whether the message [item] relays, or the one it says something about, is gone here: deleted, expired, or looked at once.
     * No purge would take a copy queued after that. What asks for a delete is no copy.
     */
    private suspend fun isOfGoneMessage(conv: String, from: String, message: String): Boolean {
        val inner = JSONObject(message)
        val type = inner.optString("type")
        if (type == MessageDeleteCodec.TYPE_MESSAGE_DELETE) return false
        // An id is its sender's choice, so a message is the sender's and the id together
        val targets = mutableListOf(from to inner.optString("id"))
        if (type == ReactionCodec.TYPE_REACTION || type == PinCodec.TYPE_PIN || type == MessageEditCodec.TYPE_MESSAGE_EDIT) {
            val body = try {
                JSONObject(inner.optString("body"))
            } catch (e: JSONException) {
                null
            }
            // An edit is of a message of its own sender; a reaction and a pin name the sender
            if (body != null) targets += (if (type == MessageEditCodec.TYPE_MESSAGE_EDIT) from else body.optString("from").ifBlank { from }) to body.optString("id")
        }
        return targets.any { (sender, id) -> dao.isGoneMessage(conv, sender, id, clock()) }
    }

    /** [isOfGoneMessage] for a copy: a `recv`, or a `sent` of a linked device, which may name what was deleted here meanwhile. */
    private suspend fun isGoneCopy(item: SyncItem, relayed: Boolean): Boolean = when {
        item is SyncItem.Recv -> isOfGoneMessage(item.conv, item.from, item.inner)
        relayed && item is SyncItem.Sent -> store.ourDid(item.conv)?.let { isOfGoneMessage(item.conv, it, item.inner) } == true
        else -> false
    }

    /** Writes the row of [item] for one device, at Maximum with the chat's queue capped; false for the copy of a message that is gone here. */
    private suspend fun insert(ownDeviceId: String, item: SyncItem, json: String, relayed: Boolean = false): Boolean {
        val queuedAt = clock()
        val kept = when {
            keepsRules(item) -> stamped(JSONObject(json), releaseFor(queuedAt)).toString()
            routes.perConversation() && currentCoroutineContext()[QueuedAtMove] != null ->
                JSONObject(json).put(SWEEP_BY, queuedAt + REPORT_LATE_MIN_MS + random.nextLong(REPORT_LATE_SPREAD_MS)).toString()
            else -> json
        }
        val row = SyncOutboxEntity(ownDeviceId = ownDeviceId, item = kept, queuedAt = queuedAt)
        val capped = conversationOf(item)?.takeIf { routes.perConversation() }
        return dao.enqueueSyncUnless(row, capped, MAX_CHAT_ITEMS, MAX_CHAT_BYTES) { isGoneCopy(item, relayed) || isOfGoneChat(item) }
    }

    /**
     * Whether [item] is a report that keeps the rules of one whatever the level is when it leaves: made at Maximum, or of a DID that is a
     * mailbox.
     */
    private suspend fun keepsRules(item: SyncItem): Boolean {
        val keys = (item as? SyncItem.Other)?.let(LinkItems::parseDeviceKeys) ?: return false
        return routes.perConversation() || mailboxes.isMailbox(keys.did)
    }

    /** Whether [item] tells of a chat that ended here after its rows were read: [chatEnded] has run and would not take the item back. */
    private suspend fun isOfGoneChat(item: SyncItem): Boolean = item is SyncItem.Other && LinkItems.parseContact(item)?.none { dao.hasConversation(it.conv) } == true

    private fun conversationOf(item: SyncItem): String? = when (item) {
        is SyncItem.Sent -> item.conv
        is SyncItem.Recv -> item.conv
        else -> null
    }

    /**
     * Queues [item] for every device of [targets] that may take it from us; true when a row was written. A `read` takes the
     * place of the one still queued for its chat and names the messages of both, and a `settings` item takes the place of the
     * queued one with the name or level it does not carry itself. A [relayed] row, one of a linked device's item, is marked:
     * it does not outlive its chat, its timer or thirty days.
     */
    private suspend fun enqueue(item: SyncItem, via: Map<String, Via> = emptyMap(), targets: List<OwnDeviceEntity>? = null, tookAway: Boolean = false, relayed: Boolean = false, successor: String? = null): Boolean {
        val devices = targets ?: dao.ownDevices()
        if (devices.isEmpty()) return false
        // Nothing of a whistle is told to another device, whichever act it was
        if ((item as? SyncItem.Recv)?.conv.orChatOf(item)?.let { store.isWhistle(it) } == true) return false
        val main = directory.isMain()
        var queued = false
        for (device in devices) {
            if (!SyncRules.mayTravel(item.t, senderIsMain = main, receiverIsMain = device.main)) continue
            val waiting = waitingLike(device.id, item)
            val next = when {
                waiting == null -> item
                item is SyncItem.Read -> joined(waiting.item as SyncItem.Read, item) ?: continue
                item is SyncItem.Settings -> {
                    val queued = waiting.item as SyncItem.Settings
                    val own = listOfNotNull(queued.takeUnless { waiting.relayed }, item.takeUnless { relayed }).singleOrNull()
                    joined(queued, item, own?.let { revBeside(it, passed = if (it === queued) item else queued) })
                }
                // One saved here since the passed on one was applied already waits under a higher rev
                item is SyncItem.Picture && relayed && (waiting.item as SyncItem.Picture).rev > item.rev -> continue
                else -> item
            }
            // Said in every settings item a main device makes for a linked one, whatever made it
            val told = if (next is SyncItem.Settings && !device.main) SyncItem.Settings(next.rev, next.name, next.level, next.nameRev, holdsUnmoved = true) else next
            val json = SyncWire.encode(told).also { encoded ->
                via[device.id]?.let { encoded.put(VIA, org.json.JSONArray(listOf(it.ours, it.theirs, it.mailbox))) }
                if (tookAway) encoded.put(HELD, 1)
                successor?.let { encoded.put(KEPT_SUCCESSOR, it) }
                // A row that holds something of ours too stays owed as ours
                if (relayed && waiting?.relayed != false) encoded.put(RELAYED, 1)
            }.toString()
            if (waiting == null && dao.countSyncItem(device.id, json) > 0) continue
            waiting?.let { dao.removeSyncItem(it.row) }
            if (insert(device.id, next, json, relayed)) queued = true
            // A linked device says what is passed on, and only so much of it waits for each of the others
            if (relayed) dao.trimRelayed(device.id, MAX_RELAYED_ITEMS)
        }
        return queued
    }

    /**
     * The rev of the item that joins the waiting level of our [own] with [passed], a name passed on, which carries no level.
     * Null leaves the later of the two.
     */
    private fun revBeside(own: SyncItem.Settings, passed: SyncItem.Settings): Long? = when {
        own.level == null -> null
        // The name is ordered by its name_rev alone, so the level keeps its own rev
        passed.nameRev != null -> own.rev
        // The name is ordered by the item's rev: the later one counts, that of the other device no later than our clock
        else -> maxOf(own.rev, minOf(passed.rev, clock()))
    }

    /** One item for [waiting] and [next]: what the later of the two says, and from the other what that one does not, under [rev] where one is given. */
    private fun joined(waiting: SyncItem.Settings, next: SyncItem.Settings, rev: Long?): SyncItem.Settings {
        val (earlier, later) = listOf(waiting, next).sortedBy { it.rev }
        // The name chosen last, where both say when; else that of the later item
        val both = listOf(later, earlier).filter { it.name != null }
        val named = if (both.all { it.nameRev != null }) both.maxByOrNull { checkNotNull(it.nameRev) } ?: later else both.first()
        return SyncItem.Settings(rev ?: later.rev, named.name, later.level ?: earlier.level, named.nameRev)
    }

    /** One read for [waiting] and [next]; null when [next] says nothing [waiting] does not. */
    private fun joined(waiting: SyncItem.Read, next: SyncItem.Read): SyncItem.Read? {
        if (waiting.until >= next.until && waiting.ids.orEmpty().containsAll(next.ids.orEmpty())) return null
        val (earlier, later) = listOf(waiting, next).sortedBy { it.until }
        return SyncWire.read(next.conv, later.until, earlier.ids.orEmpty() + later.ids.orEmpty())
    }

    private class Replaced(val row: Long, val item: SyncItem, val relayed: Boolean)

    /** The row that [item] replaces in the queue of [ownDeviceId]: the `read` of the same chat, the `settings` or the same picture; null for any other item. */
    private suspend fun waitingLike(ownDeviceId: String, item: SyncItem): Replaced? {
        val row = when (item) {
            is SyncItem.Read -> dao.waitingSyncItem(ownDeviceId, item.t, item.conv)
            is SyncItem.Settings -> dao.waitingSyncItem(ownDeviceId, item.t, "")
            is SyncItem.Picture -> dao.waitingSyncItem(ownDeviceId, item.t, item.conv.orEmpty())
            else -> null
        } ?: return null
        return SyncWire.parseItem(row.item)?.let { Replaced(row.id, it, JSONObject(row.item).has(RELAYED)) }
    }

    /** A rev above the one this device last took or sent for [scope], and above the clock, so a change made later wins on every device. */
    private suspend fun nextRev(scope: String): Long {
        val now = clock()
        val rev = maxOf(now, Revisions.held(dao.revOf(scope) ?: 0L, now) + 1)
        dao.putRev(SyncRevEntity(scope, rev))
        return rev
    }

    /**
     * One above the rev held for [scope], without the clock: for what no change of the person's made, so it outranks none made
     * elsewhere. A rev held past the ceiling of [Revisions] counts for nothing, and the clock is taken then, as for a change.
     */
    private suspend fun followingRev(scope: String): Long {
        val now = clock()
        val held = dao.revOf(scope) ?: 0L
        val rev = if (Revisions.isSound(held, now)) held + 1 else now
        dao.putRev(SyncRevEntity(scope, rev))
        return rev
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
        /** Kept with a queued row and never sent: the mailboxes it leaves between, once its chat is gone. */
        private const val VIA = "via"

        /** Kept with a row passed on from a linked device and never sent: it does not outlive its chat, its timer or thirty days. */
        private const val RELAYED = "relayed"

        /** Kept with a relayed delete that removed something here, and never sent: the cap drops it last. */
        private const val HELD = "held"

        /** Kept with a queued leave and never sent: the member it hands the group to, for a leave that is cut off and finished later. */
        private const val KEPT_SUCCESSOR = "kept_successor"

        /** Kept with a row a move queued at Maximum and never sent: when it stops waiting for a link-up of the sweep. */
        private const val SWEEP_BY = "sweep_by"

        private val LOCAL_KEYS = listOf(VIA, HELD, NOT_BEFORE, LATE_AFTER, ASKED, RELAYED, KEPT_SUCCESSOR, SWEEP_BY)

        /** What the main device does not pass on as a linked device sent it: it has a path of its own, or none is allowed. */
        private val OWN_PATHS = setOf(DidCommTypes.GROUP_REMOVE, DidCommTypes.GROUP_LEAVE, DidCommTypes.GROUP_MEMBERS, DidCommTypes.GCALL_HANDLED)

        /** At Maximum, how many items of one chat wait for one device, and how many bytes of them. */
        const val MAX_CHAT_ITEMS = 1_000
        const val MAX_CHAT_BYTES = 2L * 1024 * 1024

        /** How many rows passed on from linked devices wait for one device; the oldest go first. */
        const val MAX_RELAYED_ITEMS = 2_000

        /** How long a copy of a message waits for a device that does not take it. */
        private const val COPY_MAX_AGE_MS = 30L * 24 * 60 * 60 * 1000

        const val CONV_SCOPE = "conv:"
        const val SETTINGS_SCOPE = "settings"
        const val PICTURE_SCOPE = "picture:"
        const val TOLD_LEVEL_SCOPE = "settings-told"
        const val CONTACT_SCOPE = "contact:"
        const val CONTACT_SEEDED = "contact-seeded"

        /** Marks a chat the computers were told of while it waited for the other person. */
        const val WAITING_SCOPE = "contact-waiting:"

        /** The platform a computer names itself by. */
        private const val COMPUTER = "desktop"
        const val FLUSH_DEBOUNCE_MS = 2_000L

        /** At Maximum, how long a report of this device's keys waits after its mailbox is made: at least this, and up to the spread more. */
        const val REPORT_AFTER_MS = 3L * 60 * 60 * 1000
        const val REPORT_SPREAD_MS = 21L * 60 * 60 * 1000

        /** How long the next report of a pair waits after one left: at least this, and up to the spread more. */
        /** How long past its time a report takes a link-up of any cause: 3 to 5 days. */
        const val REPORT_LATE_MIN_MS = 3L * 24 * 60 * 60 * 1000
        const val REPORT_LATE_SPREAD_MS = 2L * 24 * 60 * 60 * 1000
        const val REPORT_GAP_MIN_MS = 6L * 60 * 60 * 1000
        const val REPORT_GAP_SPREAD_MS = 12L * 60 * 60 * 1000
        private const val REPORT_GAP_SCOPE = "report-gap:"

        /** Kept with a queued report and never sent: when it may leave. */
        private const val NOT_BEFORE = "kept_report_at"
        private const val LATE_AFTER = "kept_report_late"

        /** Kept with a report the person asked for and never sent. */
        private const val ASKED = "kept_report_asked"

        /** The results after which a frame has left, or may have. */
        private val MAY_HAVE_LEFT = setOf(WireResult.ACKED, WireResult.REFUSED, WireResult.UNCONFIRMED)

        /** How long a leave waits for the other devices to be told of it first. */
        const val LEAVE_WAIT_MS = 5_000L
        private const val BATCH_BYTES = 32 * 1024
        private const val TAG = "SYNC_FLOW"
    }
}

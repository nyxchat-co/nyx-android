package com.nyx.nyxchat.data.ratchet

import androidx.room.Room
import androidx.room.withTransaction
import com.nyx.nyxchat.data.attachments.transfer.NoOutgoingAttachments
import com.nyx.nyxchat.data.backup.BackupExporter
import com.nyx.nyxchat.data.backup.BackupImporter
import com.nyx.nyxchat.data.backup.BackupKit
import com.nyx.nyxchat.data.backup.BackupPrefs
import com.nyx.nyxchat.data.backup.DiagLogBackup
import com.nyx.nyxchat.data.backup.FakeHistory
import com.nyx.nyxchat.data.backup.FakePrefsStore
import com.nyx.nyxchat.data.backup.RoomBackupDatabase
import com.nyx.nyxchat.data.devices.DeviceDirectory
import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.navia.MediatorAuthAdvertiser
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.receipts.DeliveredReceiptBatcher
import com.nyx.nyxchat.data.receipts.testReceiptBatcher
import com.nyx.nyxchat.data.repository.DidRebindReceiver
import com.nyx.nyxchat.data.repository.MessageControlRepositoryImpl
import com.nyx.nyxchat.data.repository.MessageRepositoryImpl
import com.nyx.nyxchat.data.repository.RosterLock
import com.nyx.nyxchat.data.repository.WhistleRepositoryImpl
import com.nyx.nyxchat.data.websocket.AckTracker
import com.nyx.nyxchat.data.websocket.BlockedInbound
import com.nyx.nyxchat.data.websocket.WebSocketManager
import com.nyx.nyxchat.data.websocket.control.ControlCorrelator
import com.nyx.nyxchat.data.whistle.WhistleWire
import com.nyx.nyxchat.domain.auth.NoEngagedCallHook
import com.nyx.nyxchat.domain.backup.BackupKeySource
import com.nyx.nyxchat.domain.backup.BackupOutdated
import com.nyx.nyxchat.domain.chat.handler.IncomingChatMessageHandler
import com.nyx.nyxchat.domain.devices.MainReplacedGuard
import com.nyx.nyxchat.domain.devices.PeerDevices
import com.nyx.nyxchat.domain.message.DeferredReceipts
import com.nyx.nyxchat.domain.message.handler.IncomingDeliveredReceiptHandler
import com.nyx.nyxchat.domain.message.usecase.RetryFailedMessagesUseCase
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.model.PeerBundle
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.model.RoutedFrame
import com.nyx.nyxchat.domain.notification.IncomingNotifier
import com.nyx.nyxchat.domain.pay.PayFunding
import com.nyx.nyxchat.domain.rebind.ChatMoves
import com.nyx.nyxchat.domain.rebind.GroupMoveLeave
import com.nyx.nyxchat.domain.repository.ControlOutboxRepository
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.MediatorDidRepository
import com.nyx.nyxchat.domain.repository.NaviaRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.storage.StorageClock
import com.nyx.nyxchat.domain.websocket.model.AckResult
import com.nyx.nyxchat.domain.whistle.MailboxHold
import com.nyx.nyxchat.domain.whistle.MailboxRetries
import com.nyx.nyxchat.domain.whistle.handler.IncomingWhistleMessageHandler
import com.nyx.nyxchat.domain.whistle.model.OrgDirectory
import com.nyx.nyxchat.domain.whistle.model.Organization
import com.nyx.nyxchat.domain.whistle.repository.OrgDirectoryRepository
import com.nyx.nyxchat.openKeyGate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RuntimeEnvironment
import uniffi.navia_core.Channel
import uniffi.navia_core.DidCommMessage
import uniffi.navia_core.UnpackedMessage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor

const val ALICE = "did:peer:2.EzAlice"
const val BOB = "did:peer:2.EzBob"
const val MALLORY = "did:peer:2.EzMallory"

/** The group of the group cases and the group DIDs its members speak under. */
const val GROUP = "group-1"

/** The organisation a whistle of [RatchetPeer.seedWhistle] belongs to. */
const val WHISTLE_ORG_ID = "org_demo_news"
const val GA = "did:peer:2.EzGA"
const val GB = "did:peer:2.EzGB"
const val GC = "did:peer:2.EzGC"
const val GD = "did:peer:2.EzGD"

/** The networks a test opened, to close at its end. */
class RatchetNetworks {
    private val opened = mutableListOf<RatchetNetwork>()

    fun open(scope: TestScope) = RatchetNetwork(scope).also { opened += it }

    fun close() = opened.forEach { it.close() }
}

/** Alice and Bob of a [chatting] network, with the id of the direct conversation on each device. */
class Chat(val alice: RatchetPeer, val bob: RatchetPeer, val chatA: String, val chatB: String)

/** Alice and Bob in a direct chat, Alice holding Bob's bundle from the QR: her first message is the pre-key message. */
suspend fun RatchetNetwork.chatting(alicePickleKey: String = ""): Chat {
    val alice = peer("alice", ALICE, pickleKey = alicePickleKey)
    val bob = peer("bob", BOB)
    val chatA = alice.seedDirect(ALICE, BOB)
    val chatB = bob.seedDirect(BOB, ALICE)
    alice.service.startOutbound(ALICE, BOB, bob.service.mintBundle(BOB))
    alice.connect()
    // The first message is the pre-key message that gives Bob his session; he connects after it
    alice.send(chatA, ALICE, "hi")
    settle()
    bob.connect()
    settle()
    // The pair starts settled: Bob's receipt for "hi" has gone behind a frame of his, as it does once the two have talked
    bob.releaseReceipts(chatB, ALICE)
    return Chat(alice, bob, chatA, chatB)
}

/**
 * A group [GROUP] of the members in [dids], each on its own device under its own group DID, every
 * roster listing all the others, the sessions made as a roster makes them (the smaller DID asks).
 */
suspend fun RatchetNetwork.grouped(vararg dids: String): Map<String, RatchetPeer> {
    val devices = dids.associateWith { peer("dev-${it.takeLast(2)}", it) }
    for ((did, device) in devices) {
        device.seedGroup(GROUP, did, *dids.filter { it != did }.toTypedArray())
    }
    for ((did, device) in devices) {
        device.sealer.peersAdded(did, dids.filter { it != did })
        device.connect()
    }
    settle()
    return devices
}

/**
 * The clock every device of a [RatchetNetwork] reads, in epoch milliseconds: [startMs], what a test
 * advanced it by, and the virtual time the coroutine scheduler has passed ([virtualMs]), so a `delay`
 * that runs out moves it as it would in the app.
 */
class SimulatedClock(private val startMs: Long, private val virtualMs: () -> Long = { 0L }) {
    private var advancedMs = 0L

    val nowMs: Long get() = startMs + advancedMs + virtualMs()

    val seconds: Long get() = nowMs / 1_000

    fun advance(ms: Long) {
        advancedMs += ms
    }
}

/**
 * A frame as the fake mediator holds it, with what Navia's unpack proves about it: [from] is the
 * authcrypt sender. [id] is the outer id; [payloadKey] stands for the sealed text, so a redelivery
 * of the same frame has the same digest and a re-wrapped copy has another.
 */
class WireFrame(
    val id: String,
    val from: String,
    val to: String,
    val type: String,
    val body: String,
    val createdTimeSeconds: Long,
    var receivedAtMs: Long,
    val payloadKey: String = "frame:$id",
) {
    /** The place in the order frames were posted in. */
    internal var seq = -1

    override fun toString(): String = "WireFrame(type=$type)"
}

/** The queues of a mediator: a frame posted for a DID waits there until its device takes it. */
class FakeMediator {
    private val queues = LinkedHashMap<String, ArrayDeque<WireFrame>>()

    /** Every frame ever posted, in order. */
    val posted = mutableListOf<WireFrame>()

    fun post(frame: WireFrame) {
        frame.seq = posted.size
        posted += frame
        queues.getOrPut(frame.to) { ArrayDeque() }.addLast(frame)
    }

    /** What waits for [dids], oldest first, taken off the queues. */
    fun take(dids: Set<String>): List<WireFrame> = dids.flatMap { did -> queues[did]?.toList().orEmpty().also { queues[did]?.clear() } }.sortedBy { it.seq }

    /** Drops the [count] oldest frames waiting for [did], as the mediator does when their time to live ends; returns how many went. */
    fun expireOldest(did: String, count: Int): Int {
        val queue = queues[did] ?: return 0
        val gone = minOf(count, queue.size)
        repeat(gone) { queue.removeFirst() }
        return gone
    }

    fun waiting(dids: Set<String>): Int = dids.sumOf { queues[it]?.size ?: 0 }

    /** The frames posted for [did] of [type], in order. */
    fun postedTo(did: String, type: String? = null): List<WireFrame> = posted.filter { it.to == did && (type == null || it.type == type) }
}

/**
 * Two or more app instances over one fake mediator, each with its own database, its own engine, the
 * real ratchet service, the real outbox ([MessageRepositoryImpl]), the real inbound pipeline
 * ([WebSocketManager]) and the real chat, receipt and `init` handlers. What is faked is the edge:
 * Navia's pack and unpack (a frame is a [WireFrame] the sender's [RatchetSealer] sealed), the
 * mediator, and the cryptography itself ([FakeRatchetCrypto]), because the native engine does not
 * load on the host JVM.
 *
 * Time is [clock], and every part reads it: the ratchet service, the outbox and its stale sweep, the
 * resend window, the chat handler's stamp, a message's own time and the mediator's `received_at`; every
 * frame carries it as `created_time`. A test that moves it moves all of them together.
 */
class RatchetNetwork(private val scope: TestScope) {
    val clock = SimulatedClock(System.currentTimeMillis()) { scope.testScheduler.currentTime }
    val mediator = FakeMediator()
    val scheduler: TestCoroutineScheduler get() = scope.testScheduler

    private val peers = mutableListOf<RatchetPeer>()
    internal val packed = ConcurrentHashMap<String, WireFrame>()
    internal val unpackable = ConcurrentHashMap<String, UnpackedMessage>()

    fun peer(name: String, vararg dids: String, pickleKey: String = "", database: TestAppDatabase? = null): RatchetPeer = RatchetPeer(this, name, dids.toMutableSet(), pickleKey, database).also { peers += it }

    /** Moves the clock by a second, so messages written in a row have distinct times. */
    fun tick(seconds: Long = 1) = clock.advance(seconds * 1_000)

    /** Posts [frame] as if it came from outside any app of this network: an attacker, or a device that is not one of ours. */
    fun inject(frame: WireFrame) = mediator.post(frame)

    /**
     * Runs the network until nothing moves: every online peer takes what waits for it, and what its
     * handlers send in answer is taken in the next round. A peer that is offline keeps its queue.
     */
    suspend fun settle(maxRounds: Int = 200) {
        scope.testScheduler.advanceUntilIdle()
        repeat(maxRounds) {
            var moved = false
            for (peer in peers.toList()) {
                if (peer.online && mediator.waiting(peer.ownDids) > 0) {
                    peer.receiveWaiting()
                    moved = true
                }
            }
            scope.testScheduler.advanceUntilIdle()
            if (!moved) return
        }
        error("the network did not settle in $maxRounds rounds")
    }

    /** What went over the mediator, for a failed assertion's message: `type from>to` of every frame in order. */
    fun trace(): String = mediator.posted.joinToString(" | ") { "${it.type.substringAfterLast("/")} ${it.from.takeLast(5)}>${it.to.takeLast(5)}" }

    /** The archive [peer] would write to its backup now, through the real exporter. */
    suspend fun backupOf(peer: RatchetPeer): ByteArray {
        val kit = collaborators()
        val out = exported(peer, kit, BackupKit.passphrase())
        kit.close()
        return out
    }

    /** What a reader of the archive [peer] would write sees once it is decrypted: its records as text. */
    suspend fun archiveTextOf(peer: RatchetPeer): String {
        val kit = collaborators()
        val key = ByteArray(32) { 7 }
        val archive = exported(peer, kit, BackupKeySource.Session(key.copyOf()))
        val plain = kit.crypto.decryptingStream(ByteArrayInputStream(archive), BackupKeySource.Session(key.copyOf())).stream.readBytes().toString(Charsets.ISO_8859_1)
        kit.close()
        return plain
    }

    private suspend fun exported(peer: RatchetPeer, kit: BackupKit, key: BackupKeySource): ByteArray {
        val out = ByteArrayOutputStream()
        BackupExporter(RoomBackupDatabase(peer.database), kit.navia, DiagLogBackup, kit.crypto, kit.fileStore::fileFor, kit.prefs, kit.epoch, 1, { clock.nowMs }, Dispatchers.IO).export(out, key, false) {}
        return out.toByteArray()
    }

    /** A new device named [name] for [dids] that restored [archive] through the real importer: the conversations are back, the ratchet's tables are not. */
    suspend fun restoredFrom(archive: ByteArray, name: String, vararg dids: String, pickleKey: String = ""): RatchetPeer {
        val kit = collaborators()
        val fresh = peer(name, *dids, pickleKey = pickleKey)
        BackupImporter(
            RoomBackupDatabase(fresh.database), kit.navia, DiagLogBackup, kit.crypto, kit.fileStore::fileFor, kit.prefs, kit.userRepository, kit.onboarding, kit.epoch, kit.marker, fresh.history,
            { File(kit.noBackupDir, "restore-staging") }, { clock.nowMs }, Dispatchers.IO,
        ).restore(ByteArrayInputStream(archive), BackupKit.passphrase()) {}
        kit.close()
        return fresh
    }

    private fun collaborators() = BackupKit(
        Files.createTempDirectory("ratchet-restore").toFile().also { it.deleteOnExit() },
        prefs = FakePrefsStore(BackupPrefs(strings = mapOf("display_name" to "Alice"))),
    )

    fun close() = peers.forEach { it.close() }

    internal fun advanceUntilIdle() = scope.testScheduler.advanceUntilIdle()
}

/** What a stored message looks like to a test. */
data class StoredMessage(val conversationId: String, val senderId: String, val wireId: String, val content: String, val status: String, val timestamp: Long)

/** One app instance of a [RatchetNetwork]; see there. */
class RatchetPeer internal constructor(
    private val network: RatchetNetwork,
    val name: String,
    val ownDids: MutableSet<String>,
    pickleKey: String,
    existingDatabase: TestAppDatabase?,
) {
    private val clock = network.clock

    val database: TestAppDatabase = existingDatabase ?: run {
        val direct = Executor { it.run() }
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(direct)
            .setTransactionExecutor(direct)
            .build()
    }
    val crypto = FakeRatchetCrypto(name, pickleKey)

    /** What the restore of this device kept as the reach of its archive; empty on a device that never restored. */
    internal val history = FakeHistory()

    /** Whether this device takes what waits for it; an offline one keeps its queue at the mediator. */
    var online = true

    /** The delivery ids this device ACKed, in order. */
    val acked = mutableListOf<String>()

    /** The documents the inbound pipeline handed to the handlers, in order. */
    val handled = mutableListOf<JSONObject>()

    private val scope = CoroutineScope(StandardTestDispatcher(network.scheduler) + SupervisorJob())
    private val keyGate = openKeyGate()
    private var deliveries = 0
    private var lastStamp = 0L

    internal val transaction = object : DatabaseTransactionRunner {
        override suspend fun <R> invoke(block: suspend () -> R): R = database.withTransaction { block() }
    }
    private val provider = object : RatchetCryptoProvider {
        override fun get(): RatchetCrypto = crypto

        override fun release() = Unit
    }
    private val directory = RoomRatchetPeerDirectory(database.conversationDao(), database.contactDao(), database.groupMemberDao(), database.groupInviteDao(), database.messageDao(), history, DeviceDirectory(database.deviceDao()), database.deviceDao(), database.messageControlOutboxDao(), StorageClock { 1_000L }, mock())

    /**
     * The DIDs of this device that are whistle accounts: what leaves from one goes on a link of its own
     * ([whistleWire]) and never on the main socket, as in the app. Filled by [seedWhistle].
     */
    val whistleDids = mutableSetOf<String>()

    /** Whether the whistle links are authenticated; a send on a link that is down packs nothing and its row waits. */
    var whistleLinksUp = true

    /** The whistle accounts whose link was asked to connect and pick up what it owes, in order. */
    val whistleWakes = mutableListOf<String>()

    /**
     * The whistle links, as far as the ratchet and the outbox see them: a frame sent from a whistle
     * account is packed and sealed like any other, and the fake mediator takes it when the link is up.
     */
    private val whistleWire = object : WhistleWire {
        override suspend fun carries(did: String): Boolean = did in whistleDids

        override fun isUp(whistleDid: String): Boolean = whistleLinksUp

        override fun wake(whistleDid: String) {
            whistleWakes += whistleDid
        }

        override suspend fun send(whistleDid: String, to: String, envelope: String, openNavia: Boolean, dial: Boolean): AckResult {
            if (!whistleLinksUp) {
                if (dial) whistleWakes += whistleDid
                return AckResult.NotConnected
            }
            post(pack(envelope, whistleDid, to))
            return AckResult.Acked
        }

        override suspend fun sendUnconfirmed(whistleDid: String, to: String, envelope: String, openNavia: Boolean): Boolean {
            if (!whistleLinksUp) return false
            post(pack(envelope, whistleDid, to))
            return true
        }

        override fun holdFor(whistleDid: String, millis: Long) = Unit

        override fun wakeAfter(whistleDid: String, millis: Long) {
            whistleWakes += whistleDid
        }

        override fun retire(whistleDid: String) = Unit
    }

    private lateinit var initSender: RatchetInitSender
    internal lateinit var messages: MessageRepositoryImpl
        private set
    private lateinit var receiptBatcher: DeliveredReceiptBatcher
    private val controlOutbox: ControlOutboxRepository = mock()

    val service: RatchetService = RatchetService(
        database.ratchetDao(),
        database.inboxJournalDao(),
        transaction,
        provider,
        directory,
        dagger.Lazy { initSender },
        { clock.nowMs },
    )
    val sealer = RatchetSealer(dagger.Lazy { service }, DeviceDirectory(database.deviceDao()))
    private val chatLines = MessageControlRepositoryImpl(database.messageDao(), database.conversationDao(), database.contactDao(), database.groupMemberDao(), database.avatarDao(), transaction) { clock.nowMs }
    val advertiser: MediatorAuthAdvertiser = mock()

    /** For each time the backup was marked as out of date, whether that was inside a database transaction. */
    val backupMarkedInTransaction = mutableListOf<Boolean>()
    private val backup = BackupOutdated { backupMarkedInTransaction += database.openHelper.writableDatabase.inTransaction() }

    /** For each time marks were forgotten: of which DIDs, and whether that was inside a database transaction. */
    val marksForgotten = mutableListOf<Pair<List<String>, Boolean>>()
    private val pay = object : PayFunding by PayFunding.None {
        override suspend fun forget(dids: Collection<String>) {
            marksForgotten += dids.toList() to database.openHelper.writableDatabase.inTransaction()
        }
    }
    val sessions = RatchetSessionsImpl(
        dagger.Lazy { service }, dagger.Lazy { messages }, directory, dagger.Lazy { initSender }, dagger.Lazy { controlOutbox }, dagger.Lazy { chatLines }, PeerDevices.None, dagger.Lazy { mock() }, MainReplacedGuard.None,
        object : com.nyx.nyxchat.domain.devices.LinkedDevices {
            override fun observe() = kotlinx.coroutines.flow.emptyFlow<List<com.nyx.nyxchat.domain.devices.AccountDevice>>()

            override suspend fun isMain() = true
        },
        dagger.Lazy { advertiser },
        backup,
        pay,
        MailboxHold.None,
        { clock.nowMs },
    )

    private val navia: NaviaManager = mock()
    private val socket: WebSocketRepository = mock()
    internal val groups: GroupRepository = mock {
        // Every member a test lists was in the group when its messages were written
        onBlocking { getMembersJoinedAfter(any(), any()) } doReturn emptyList()
    }

    private val manager: WebSocketManager
    private var connection: Job? = null

    private class WhistleHandlerParts(val mediatorDids: MediatorDidRepository, val notifier: IncomingNotifier, val receipts: IncomingDeliveredReceiptHandler)

    private lateinit var whistleHandlerParts: WhistleHandlerParts

    init {
        runBlocking {
            whenever(navia.packRouted(any(), any(), any())).doSuspendableAnswer { pack(it.getArgument(0), it.getArgument(1), it.getArgument(2)) }
            whenever(navia.packRoutedIfOpen(any(), any(), any())).doSuspendableAnswer { pack(it.getArgument(0), it.getArgument(1), it.getArgument(2)) }
            whenever(navia.awaitsRatchetSession(any(), any())).doSuspendableAnswer { sealer.awaits(it.getArgument(0), it.getArgument(1)) }
            whenever(navia.unpackIfOpen(any())).thenAnswer { invocation ->
                network.unpackable[invocation.getArgument<String>(0)] ?: throw IllegalStateException("not a DIDComm frame")
            }
            whenever(navia.packDirectIfOpen(any(), any(), any())).thenAnswer { invocation ->
                acked += JSONObject(invocation.getArgument<String>(0)).getJSONObject("body").getJSONArray("ids").getString(0)
                "packed-ack"
            }
            whenever(navia.getIfOpen(any(), any())).thenReturn("")
            whenever(navia.isWhistleDidIfOpen(any())).thenReturn(false)
            whenever(navia.isMailboxDidIfOpen(any())).thenReturn(false)
            whenever(socket.isConnected).thenReturn(MutableStateFlow(true))
            whenever(socket.updateRequired).thenReturn(MutableStateFlow(null))
            whenever(socket.awaitConnected(any())).thenReturn(true)
            whenever(socket.sendRouted(any())).doSuspendableAnswer { post(it.getArgument(0)) }
            whenever(socket.sendRoutedUnconfirmed(any())).doSuspendableAnswer { post(it.getArgument(0)) }
            whenever(groups.getOurGroupDid(any())).doSuspendableAnswer { database.groupMemberDao().getOurGroupDid(it.getArgument(0)) }
            whenever(groups.getOtherMemberDids(any())).doSuspendableAnswer { database.groupMemberDao().getOtherMemberDids(it.getArgument(0)) }
            whenever(groups.findGroupIdByMemberDid(any())).doSuspendableAnswer {
                val rows = database.groupMemberDao().findAllRowsByGroupDid(it.getArgument(0))
                if (rows.any { row -> row.isSelf }) null else rows.map { row -> row.groupId }.distinct().singleOrNull()
            }
        }
        val mediatorDids: MediatorDidRepository = mock()
        runBlocking { whenever(mediatorDids.getOwnMediatorDid()).thenReturn("did:peer:2.EzServerFacingDid") }
        initSender = RatchetInitSender(dagger.Lazy { service }, dagger.Lazy { navia }, dagger.Lazy { socket }, dagger.Lazy { whistleWire }, scope)
        // The real queue on the network's virtual time: a receipt leaves behind the peer's next frame, inside settle()
        receiptBatcher = testReceiptBatcher(dagger.Lazy { messages }, scope)
        messages = MessageRepositoryImpl(
            messageDao = database.messageDao(),
            conversationDao = database.conversationDao(),
            groupMemberDao = database.groupMemberDao(),
            groupInviteDao = database.groupInviteDao(),
            groupRosterOutboxDao = database.groupRosterOutboxDao(),
            contactDao = database.contactDao(),
            naviaManager = navia,
            webSocketRepository = socket,
            groupRepository = groups,
            transaction = transaction,
            mediatorAuthAdvertiser = mock(),
            chatDeleteOutboxDao = org.mockito.kotlin.mock(),
            outgoingAttachments = NoOutgoingAttachments,
            whistleWire = whistleWire,
            clock = { clock.nowMs },
            receipts = receiptBatcher,
        )
        manager = WebSocketManager(
            okHttpClient = mock<OkHttpClient>(),
            userPreferences = mock(),
            naviaManager = navia,
            mediatorDidRepository = mediatorDids,
            inboxJournalDao = dagger.Lazy { database.inboxJournalDao() },
            ackTracker = AckTracker(),
            controlCorrelator = ControlCorrelator(),
            lockDeadlineCheck = { false },
            engagedCallHook = NoEngagedCallHook(),
            keyGate = keyGate,
            isInForeground = { true },
            coroutineScope = scope,
            ratchet = dagger.Lazy { service },
            wallClockMs = { clock.nowMs },
            blocked = BlockedInbound(dagger.Lazy { database.conversationDao() }),
        )
        val notifier: IncomingNotifier = mock()
        val chat = IncomingChatMessageHandler(messages, groups, notifier, receiptBatcher, mock()) { clock.nowMs }
        val receipts = IncomingDeliveredReceiptHandler(messages, groups, DeferredReceipts())
        whistleHandlerParts = WhistleHandlerParts(mediatorDids, notifier, receipts)
        manager.addMessageHandler("record") { handled += JSONObject(it) }
        manager.addMessageHandler("init") { sessions.handleInit(it) }
        manager.addMessageHandler("chat") { chat.handleMessage(it) }
        manager.addMessageHandler("receipt") { receipts.handleMessage(it) }
    }

    // the edge: what Navia would do

    private suspend fun pack(envelope: String, from: String, to: String): RoutedFrame {
        val json = JSONObject(envelope)
        val plain = DidCommMessage(
            id = json.optString("id"),
            msgType = json.optString("type"),
            body = json.optString("body"),
            from = from,
            to = listOf(to),
            createdTime = null,
        )
        // The choke point, as NaviaManager.outboundMessage runs it: sealed unless the type goes bare
        // As NaviaManager hands the pack: the time a resend of history names rides in the inner message
        val sentAt = json.opt(RatchetWire.FIELD_SENT_AT).let { if (it is Int || it is Long) (it as Number).toLong() else null }
        val sealed = sealer.seal(plain, from, to, sentAt)
        val frame = WireFrame(sealed.id, from, to, sealed.msgType, sealed.body, clock.seconds, clock.nowMs)
        network.packed[frame.id] = frame
        return RoutedFrame(frame.id, frame.id)
    }

    private fun post(routed: RoutedFrame) {
        // The mediator's `received_at` is when it took the frame, which is after the pack
        network.mediator.post(checkNotNull(network.packed.remove(routed.frame)) { "an unknown frame" }.also { it.receivedAtMs = clock.nowMs })
    }

    // seeding

    /** A direct conversation between [ourDid] and [peerDid]; its id is returned. */
    suspend fun seedDirect(ourDid: String, peerDid: String): String {
        val id = "c-$ourDid-$peerDid"
        database.conversationDao().insertConversation(
            ConversationMapper.toEntity(
                Conversation(
                    id = id,
                    name = "Chat",
                    participants = listOf(participant(ourDid, true), participant(peerDid, false)),
                    lastMessage = null,
                    unreadCount = 0,
                    isPinned = false,
                    createdAt = 0L,
                    updatedAt = 0L,
                    type = ConversationType.DIRECT,
                    status = ConversationStatus.ACTIVE,
                    avatarUrl = null,
                ),
            ),
        )
        return id
    }

    /**
     * An active whistle thread of the organisation [orgId] between our whistle account [ourDid] and the
     * organisation's thread DID [organisationDid]; its id is returned. [ourDid] becomes a whistle account
     * of this device ([whistleDids]).
     */
    suspend fun seedWhistle(ourDid: String, organisationDid: String, orgId: String = WHISTLE_ORG_ID): String {
        val id = "w-$ourDid"
        database.conversationDao().insertConversation(
            ConversationMapper.toEntity(
                Conversation(
                    id = id,
                    name = "Organisation",
                    participants = listOf(participant(ourDid, true), participant(organisationDid, false)),
                    lastMessage = null,
                    unreadCount = 0,
                    isPinned = false,
                    createdAt = 0L,
                    updatedAt = 0L,
                    type = ConversationType.WHISTLE,
                    status = ConversationStatus.ACTIVE,
                    avatarUrl = null,
                    orgId = orgId,
                ),
            ),
        )
        whistleDids += ourDid
        return id
    }

    /**
     * Registers the real whistle handler and repository over this device's database, outbox and ratchet:
     * what the app does with a `thread-rebind` that arrived inside the ratchet. The directory it reads
     * lists [directoryDid] for [WHISTLE_ORG_ID]; Navia's ratchet calls go to this device's [sealer]. The
     * repository writes the organisation participant through [conversationDao], so a test can hand it
     * a DAO whose write fails, and it is returned for a test that wants to call it directly.
     */
    fun handleWhistles(directoryDid: String, conversationDao: ConversationDao = database.conversationDao()): WhistleRepositoryImpl {
        val navia = rebindingNavia()
        val directory: OrgDirectoryRepository = mock()
        whenever(directory.observeDirectory()).thenReturn(flowOf(OrgDirectory(1L, "2026-11-26T00:00:00Z", 1_798_243_200_000L, listOf(whistleOrganisation(directoryDid)), "key-1")))
        val repository = WhistleRepositoryImpl(
            orgDirectoryRepository = directory,
            naviaRepository = navia,
            whistleWire = whistleWire,
            messageRepository = messages,
            conversationDao = conversationDao,
            messageDao = database.messageDao(),
            groupMemberDao = database.groupMemberDao(),
            userRepository = mock(),
            whistleAttachments = mock(),
            mediatorOrigin = MediatorOriginConfig("https://mediator.example.org"),
            mediatorDidRepository = whistleHandlerParts.mediatorDids,
            ratchetSessions = dagger.Lazy { sessions },
            retries = dagger.Lazy { MailboxRetries { } },
        )
        val handler = IncomingWhistleMessageHandler(repository, whistleHandlerParts.receipts, whistleHandlerParts.notifier, mock())
        manager.addMessageHandler("whistle") { handler.handleMessage(it) }
        return repository
    }

    private fun rebindingNavia(): NaviaRepository = mock<NaviaRepository>().also { navia ->
        runBlocking {
            whenever(navia.rebindRatchetPeer(any(), any(), any(), any(), any())).doSuspendableAnswer {
                sealer.rebindPeer(it.getArgument(0), it.getArgument(1), it.getArgument(2), it.getArgument<PeerBundle>(3), it.getArgument<suspend () -> Unit>(4))
                Result.Success(Unit)
            }
        }
    }

    /** Registers the real receiver of a `did-rebind`: a contact of this device can move its chat to another DID. */
    fun handleMoves() {
        val receiver = DidRebindReceiver(
            database.conversationDao(), database.contactDao(), database.messageDao(), database.groupMemberDao(), database.groupInviteDao(),
            database.groupRosterOutboxDao(), database.groupLeaveOutboxDao(), database.groupRemoveOutboxDao(),
            dagger.Lazy { GroupMoveLeave.None }, mock(), RosterLock(), rebindingNavia(), whistleHandlerParts.mediatorDids, mock(), dagger.Lazy { ChatMoves.None }, dagger.Lazy { advertiser },
        )
        manager.addMessageHandler("rebind") { if (JSONObject(it).optString("type") == DidCommTypes.DID_REBIND) receiver.applyReceived(it) }
    }

    /** Tells [peerDid] that the chat held under [oldDid] goes on under [newDid], inside the session of [oldDid]. */
    suspend fun sendMove(oldDid: String, peerDid: String, newDid: String) {
        val body = JSONObject().put("did", newDid).put("rk", service.mintBundle(newDid).encoded())
        post(pack(JSONObject().put("id", java.util.UUID.randomUUID().toString()).put("type", DidCommTypes.DID_REBIND).put("body", body).toString(), oldDid, peerDid))
    }

    private fun whistleOrganisation(did: String) = Organization(
        id = WHISTLE_ORG_ID,
        name = "Organisation",
        description = "",
        kind = "media",
        topics = emptyList(),
        did = did,
        logoUrl = null,
        website = null,
        verified = true,
        verification = null,
        languages = emptyList(),
        countries = emptyList(),
        responseTimeHint = null,
        active = true,
        policyUrl = null,
        retentionDays = 90,
    )

    /** A group conversation where we speak as [ourGroupDid] and [memberDids] are the other members; the group id is returned. */
    suspend fun seedGroup(groupId: String, ourGroupDid: String, vararg memberDids: String): String {
        database.conversationDao().insertConversation(
            ConversationMapper.toEntity(
                Conversation(
                    id = groupId,
                    name = "Group",
                    participants = listOf(participant(ourGroupDid, true)) + memberDids.map { participant(it, false) },
                    lastMessage = null,
                    unreadCount = 0,
                    isPinned = false,
                    createdAt = 0L,
                    updatedAt = 0L,
                    type = ConversationType.GROUP,
                    status = ConversationStatus.ACTIVE,
                    avatarUrl = null,
                ),
            ),
        )
        database.groupMemberDao().insertMember(GroupMemberEntity(groupId = groupId, groupDid = ourGroupDid, displayName = "Me", isSelf = true, addedAt = 1L))
        memberDids.forEach { addMember(groupId, it, ourGroupDid) }
        return groupId
    }

    /** Lists [memberDid] in the group, as a roster that names it is applied. */
    suspend fun addMember(groupId: String, memberDid: String, addedBy: String) {
        database.groupMemberDao().insertMember(GroupMemberEntity(groupId = groupId, groupDid = memberDid, displayName = "Member", addedAt = 1L, addedByDid = addedBy))
    }

    fun participant(did: String, isCurrentUser: Boolean) = Participant(
        userId = did,
        displayName = if (isCurrentUser) "Me" else "Peer",
        avatarUrl = null,
        role = ParticipantRole.MEMBER,
        joinedAt = 0L,
        isCurrentUser = isCurrentUser,
    )

    // what the user does

    /**
     * Types [text] into [conversationId] as [senderDid] and sends it; the stored row is returned. The
     * message is written at [at] when given (a message composed earlier than it is posted), and
     * otherwise at the network's time, as the outbox stamps it, and strictly after the last one.
     */
    suspend fun send(
        conversationId: String,
        senderDid: String,
        text: String,
        id: String = java.util.UUID.randomUUID().toString(),
        at: Long? = null,
        replyTo: com.nyx.nyxchat.domain.model.ReplyTo? = null,
    ): Message {
        lastStamp = at ?: maxOf(clock.nowMs, lastStamp + 1)
        val message = Message(
            id = id,
            conversationId = conversationId,
            senderId = senderDid,
            content = text,
            timestamp = lastStamp,
            status = MessageStatus.SENDING,
            type = MessageType.TEXT,
            replyTo = replyTo,
        )
        return messages.sendMessage(message)
    }

    /**
     * The outbox's sweep of rows stranded in `SENDING`, as the app runs it at each connect: a row older
     * than a minute that nothing is working on and no session is awaited for goes `FAILED`.
     */
    suspend fun sweepStale() {
        messages.failStaleSendingMessages(olderThan = clock.nowMs - RetryFailedMessagesUseCase.STALE_SENDING_TIMEOUT_MS)
    }

    /** The connection becomes usable: what the app does at each authentication for the ratchet (restore announcement, then the flush). */
    fun connect() {
        connection?.cancel()
        connection = scope.launch {
            launch { sessions.announceRestored() }
            sessions.flushUntilCancelled { }
        }
        network.advanceUntilIdle()
    }

    /** The connection ends: the flush stops. */
    fun disconnect() {
        connection?.cancel()
        connection = null
    }

    // inbound

    internal suspend fun receiveWaiting() {
        for (frame in network.mediator.take(ownDids)) deliver(frame)
    }

    /**
     * Hands [frame] to the inbound pipeline as a new delivery of it, and lets the pipeline run: to the
     * end of every wait it has started, or, with [waitForTimers] false, only to what is due now, so
     * frames that arrive close together find the device still waiting.
     */
    suspend fun deliver(frame: WireFrame, waitForTimers: Boolean = true) {
        // A millisecond a delivery, so sessions made one after the other are told apart by time as they are on a device
        clock.advance(1)
        network.unpackable[frame.payloadKey] = UnpackedMessage(
            id = frame.id,
            msgType = frame.type,
            body = frame.body,
            from = frame.from,
            to = listOf(frame.to),
            createdTime = frame.createdTimeSeconds.toULong(),
            expiresTime = (frame.createdTimeSeconds + 30L * 24 * 3600).toULong(),
            channel = Channel.BARE,
        )
        val delivery = JSONObject()
            .put("delivery_id", "d-$name-${deliveries++}")
            .put("json", frame.payloadKey)
            .put("received_at", frame.receivedAtMs)
        manager.onInboundFrame(delivery.toString())
        if (waitForTimers) network.advanceUntilIdle() else network.scheduler.runCurrent()
    }

    // what a test looks at

    /** The stored messages of [conversationId], oldest first. */
    fun messagesOf(conversationId: String): List<StoredMessage> = rows("SELECT conversation_id, sender_id, wire_id, content, status, timestamp FROM messages WHERE conversation_id = ? ORDER BY timestamp, rowid", conversationId)

    /** Every stored message, oldest first. */
    fun allMessages(): List<StoredMessage> = rows("SELECT conversation_id, sender_id, wire_id, content, status, timestamp FROM messages ORDER BY timestamp, rowid")

    private fun rows(sql: String, vararg args: String): List<StoredMessage> = database.openHelper.readableDatabase.query(sql, args).use { c ->
        buildList {
            while (c.moveToNext()) add(StoredMessage(c.getString(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4), c.getLong(5)))
        }
    }

    /**
     * Sends the `delivered` receipts this device owes [peerDid] in [conversationId] now, as the next frame of its user to
     * that peer would carry them (or, for a whistle's organisation, as the gateway answers at once), and lets them travel.
     */
    suspend fun releaseReceipts(conversationId: String, peerDid: String) {
        receiptBatcher.release(conversationId, peerDid)
        network.settle()
    }

    /** The status of the message [senderDid] sent under [wireId], or null when none is stored. */
    fun statusOf(senderDid: String, wireId: String): String? = allMessages().firstOrNull { it.senderId == senderDid && it.wireId == wireId }?.status

    /** How many rows of the inbound journal are [state] (`PENDING`, `DONE`, `DEAD`). */
    fun journalRows(state: String): Int = database.openHelper.readableDatabase.query("SELECT COUNT(*) FROM inbox_journal WHERE state = ?", arrayOf(state)).use {
        it.moveToFirst()
        it.getInt(0)
    }

    /** How many rows [table] holds. */
    fun rowCount(table: String): Int = database.openHelper.readableDatabase.query("SELECT COUNT(*) FROM $table").use {
        it.moveToFirst()
        it.getInt(0)
    }

    suspend fun sessionCount(ourDid: String, peerDid: String): Int = database.ratchetDao().sessionCount(ourDid, peerDid)

    /** The texts [senderDid] has stored in [conversationId], in order. */
    fun textsFrom(conversationId: String, senderDid: String): List<String> = messagesOf(conversationId).filter { it.senderId == senderDid }.map { it.content }

    fun close() {
        scope.cancel()
        runCatching { database.close() }
    }
}

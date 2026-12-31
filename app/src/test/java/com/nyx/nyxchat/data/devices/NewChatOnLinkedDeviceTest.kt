package com.nyx.nyxchat.data.devices

import androidx.room.Room
import com.nyx.nyxchat.TEST_PEER_BUNDLE
import com.nyx.nyxchat.data.attachments.transfer.transactionRunner
import com.nyx.nyxchat.data.backup.RoomBackupDatabase
import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.navia.MediatorAuthAdvertiser
import com.nyx.nyxchat.data.repository.ContactRepositoryImpl
import com.nyx.nyxchat.data.repository.ContactVerificationRepositoryImpl
import com.nyx.nyxchat.data.repository.GroupRepositoryImpl
import com.nyx.nyxchat.data.sync.RecordingStore
import com.nyx.nyxchat.data.sync.SyncApplier
import com.nyx.nyxchat.data.sync.SyncOutbox
import com.nyx.nyxchat.data.sync.SyncRoutes
import com.nyx.nyxchat.data.sync.SyncStore
import com.nyx.nyxchat.domain.backup.BackupResult
import com.nyx.nyxchat.domain.backup.BackupSummary
import com.nyx.nyxchat.domain.backup.LinkArchive
import com.nyx.nyxchat.domain.control.ControlWire
import com.nyx.nyxchat.domain.control.WireResult
import com.nyx.nyxchat.domain.devices.JoinAccountUseCase
import com.nyx.nyxchat.domain.devices.MainReplacedGuard
import com.nyx.nyxchat.domain.devices.SnapshotSender
import com.nyx.nyxchat.domain.invite.model.pendingDirectConversation
import com.nyx.nyxchat.domain.invite.repository.InviteRepository
import com.nyx.nyxchat.domain.invite.usecase.ProcessInviteAcceptUseCase
import com.nyx.nyxchat.domain.invite.usecase.SendInviteMessageUseCase
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.IncomingGroupInvite
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.domain.repository.NaviaRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.sync.SyncWire
import com.nyx.nyxchat.domain.websocket.model.SendUnconfirmedException
import com.nyx.nyxchat.domain.whistle.MailboxHold
import com.nyx.nyxchat.domain.whistle.ReceiveDidFactory
import com.nyx.nyxchat.routed
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.Executor

/** A chat made on the main device after a device was linked, from the act that makes it to the open chat list of that device (protocol 7.7, `contact`). */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class NewChatOnLinkedDeviceTest {

    private companion object {
        const val PHONE_LINK = "did:peer:link-phone"
        const val LINKED_LINK = "did:peer:link-linked"
        const val PEER = "did:peer:ana"
        const val OURS = "did:peer:ours-for-ana"
        const val SOON = SyncOutbox.FLUSH_DEBOUNCE_MS + 1
    }

    private val open = mutableListOf<TestAppDatabase>()

    @After
    fun tearDown() = open.forEach { it.close() }

    private fun database(): TestAppDatabase {
        val direct = Executor { it.run() }
        return Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(direct)
            .setTransactionExecutor(direct)
            .build()
            .also { open += it }
    }

    private fun contactsOf(db: TestAppDatabase) = ContactRows(RoomBackupDatabase(db), OwnRoots(db.conversationDao(), db.groupMemberDao()), db.conversationDao())

    /** The linked device, with its chat list open. */
    private inner class Linked(scope: TestScope) {
        val db = database()
        var awaitsSnapshot = false
        val join: JoinAccountUseCase = mock { on { awaitsSnapshot() } doAnswer { awaitsSnapshot } }
        val messagesOf = mutableListOf<String>()

        /** The names and states the list shows now. */
        var list = emptyList<Pair<String?, ConversationStatus>>()
        private val store = object : SyncStore by RecordingStore() {
            override suspend fun storeSent(conversationId: String, inner: JSONObject) = (db.conversationDao().getConversationById(conversationId) != null).also { if (it) messagesOf += conversationId }
        }
        private val items = LinkSyncItems({ join }, { mock() }, { mock() }, { mock() }, { mock() }, { mock() }, { mock() }, { mock() }, { contactsOf(db) })
        val applier = SyncApplier(db.deviceDao(), DeviceDirectory(db.deviceDao()), store) { device, item -> items.take(device, item) }

        init {
            scope.backgroundScope.launch {
                db.conversationDao().getActiveConversations().collect { rows -> list = rows.map(ConversationMapper::toDomainModel).map { it.displayName to it.status } }
            }
        }
    }

    private inner class Phone(private val linked: Linked, scope: TestScope, routes: SyncRoutes = SyncRoutes.LinkPair, hold: MailboxHold = MailboxHold.None) {
        val db = database()
        private val bob = pendingDirectConversation("did:key:zBob", "did:key:zOursForBob", "Me", "Bob").copy(status = ConversationStatus.ACTIVE)

        /** The kinds of the items of every frame that left. */
        val frames = mutableListOf<List<String>>()
        var whileSending: suspend () -> Unit = {}
        private val wire = object : ControlWire {
            override suspend fun send(envelope: String, from: String, to: String, dial: Boolean): WireResult {
                val body = JSONObject(envelope).get("body")
                frames += SyncWire.parse(body).map { it.t }
                linked.applier.apply(from, to, body)
                whileSending()
                return WireResult.ACKED
            }
        }
        private val directory = DeviceDirectory(db.deviceDao())
        val outbox = SyncOutbox(db.deviceDao(), directory, RecordingStore(), wire, routes, MainReplacedGuard.None, contactsOf(db), scope.backgroundScope, mailboxes = hold) { System.currentTimeMillis() }
        private val messages: MessageRepository = mock {
            onBlocking { findPendingDirectConversations(any()) } doSuspendableAnswer {
                db.conversationDao().getConversationsByType("DIRECT").map(ConversationMapper::toDomainModel).filter { it.status == ConversationStatus.PENDING }
            }
        }
        private val accept = ProcessInviteAcceptUseCase(
            messages,
            ContactRepositoryImpl(db.contactDao(), db.conversationDao(), db.contactPictureDao(), db.transactionRunner()),
            ContactVerificationRepositoryImpl(db.conversationDao(), db.contactDao(), db.messageControlOutboxDao(), db.ratchetDao(), db.transactionRunner(), mock(), mock(), messages, { mock() }) { 1L },
            mock(),
            mock(),
            mock(),
            NewContactRingsImpl(db.conversationDao(), db.deviceDao(), directory, { mock() }, { outbox }),
        )
        private val invites: InviteRepository = mock()
        private val sendInvite = SendInviteMessageUseCase(invites) { outbox }

        /** Links the device [id] to this phone, which has one chat already: with Bob, who invites to a group. */
        suspend fun link(id: String, platform: String = "desktop", name: String = "Laptop") {
            if (db.conversationDao().getConversationById(bob.id) == null) db.conversationDao().insertConversation(ConversationMapper.toEntity(bob))
            db.deviceDao().putOwnDevice(OwnDeviceEntity(id, name, platform, main = false, linkOurDid = PHONE_LINK, linkPeerDid = LINKED_LINK))
            linked.db.deviceDao().putOwnDevice(OwnDeviceEntity(id, "Phone", "android", main = true, linkOurDid = LINKED_LINK, linkPeerDid = PHONE_LINK))
        }

        suspend fun unlink(id: String) {
            db.deviceDao().deleteOwnDevice(id)
            linked.db.deviceDao().deleteOwnDevice(id)
        }

        suspend fun scan(outcome: kotlin.Result<String> = kotlin.Result.success("")): String {
            val chat = pendingDirectConversation(PEER, OURS, "Me", "Ana")
            db.conversationDao().insertConversation(ConversationMapper.toEntity(chat))
            whenever(invites.sendInviteMessage(any(), any(), any(), any(), any(), anyOrNull(), anyOrNull())).thenReturn(outcome)
            sendInvite(OURS, PEER, "9f86d081", "Me", TEST_PEER_BUNDLE.inviteKeys())
            return chat.id
        }

        suspend fun peerAccepts() {
            val body = JSONObject().put("nonce", "9f86d081").put("ime", "Ana")
            accept(JSONObject().put("id", "m").put("type", "https://didcomm.org/navia/1.0/invite-accept").put("from", PEER).put("to", JSONArray().put(OURS)).put("body", body).toString())
        }

        suspend fun send(chat: String) = outbox.sent(chat, """{"id":"${UUID.randomUUID()}","type":"https://example.org/protocols/basic/1.0/message","body":"hello"}""", 1L)

        val groups: GroupRepositoryImpl by lazy {
            val navia: NaviaRepository = mock {
                onBlocking { startRatchetSession(any(), any(), any()) } doReturn Result.Success(Unit)
                onBlocking { mintRatchetBundle(any()) } doReturn Result.Success(TEST_PEER_BUNDLE)
                onBlocking { packRouted(any(), any(), any()) } doReturn Result.Success(routed("packed"))
            }
            val socket: WebSocketRepository = mock {
                on { isConnected } doReturn MutableStateFlow(true)
                onBlocking { hasMailboxRoute(anyOrNull()) } doReturn false
            }
            val advertiser: MediatorAuthAdvertiser = mock { onBlocking { advertise(any(), any(), any()) } doReturn Result.Success(Unit) }
            val dids = object : ReceiveDidFactory by ReceiveDidFactory.None {
                override suspend fun create(serviceEndpoint: String, routingKeys: List<String>, conversation: String?, replaces: String?) = "did:key:z${UUID.randomUUID()}"
            }
            GroupRepositoryImpl(
                groupInviteDao = db.groupInviteDao(),
                groupMemberDao = db.groupMemberDao(),
                groupRosterOutboxDao = db.groupRosterOutboxDao(),
                groupLeaveOutboxDao = db.groupLeaveOutboxDao(),
                groupRemoveOutboxDao = db.groupRemoveOutboxDao(),
                groupInviteAnswerOutboxDao = db.groupInviteAnswerOutboxDao(),
                groupPendingRemovalDao = db.groupPendingRemovalDao(),
                groupPendingFrameDao = db.groupPendingFrameDao(),
                endedGroupMembershipDao = db.endedGroupMembershipDao(),
                conversationDao = db.conversationDao(),
                messageDao = db.messageDao(),
                naviaManager = mock(),
                naviaRepository = navia,
                webSocketRepository = socket,
                userRepository = mock(),
                transaction = db.transactionRunner(),
                mediatorAuthAdvertiser = advertiser,
                mediatorOrigin = MediatorOriginConfig("https://mediator.example.org"),
                controlOutbox = { mock() },
                receiveDids = dids,
                sync = { outbox },
            )
        }

        suspend fun joinGroup() {
            groups.storeIncomingInvite(IncomingGroupInvite("g1", "did:key:zBobGroup", "did:key:zBob", "Bob", nonce = "n1", receivedAt = 1L, groupName = "Hikers", bundle = TEST_PEER_BUNDLE)).getOrThrow()
            groups.acceptIncomingInvite(checkNotNull(db.groupInviteDao().findIncomingInvite("n1", "g1")).id, "Me").getOrThrow()
        }
    }

    /** Every chat on mailboxes of its own, which the linked device has none of yet for a new one. */
    private val perChat = object : SyncRoutes {
        override fun perConversation() = true

        override suspend fun pairOf(device: OwnDeviceEntity, conversationId: String): Pair<String, String>? = null

        override suspend fun conversationOf(from: String, to: String): String? = null
    }

    private fun TestScope.soon() {
        advanceTimeBy(SOON)
        runCurrent()
    }

    @Test
    fun `below Maximum a new contact is on the computer in seconds, waiting and then active, and each is told once`() = runTest {
        for (outcome in listOf(kotlin.Result.success(""), kotlin.Result.failure(SendUnconfirmedException("")))) {
            val computer = Linked(this)
            val phone = Phone(computer, this)
            // A computer linked before and removed since has left the chats counted as told
            phone.link("before")
            phone.outbox.flush()
            phone.unlink("before")
            phone.link("now")

            val chat = phone.scan(outcome)
            soon()
            assertEquals(listOf("Ana" to ConversationStatus.PENDING), computer.list)

            phone.peerAccepts()
            soon()
            assertEquals(listOf("Ana" to ConversationStatus.ACTIVE), computer.list)
            assertEquals("Ana", computer.db.contactDao().getContactByDid(PEER)?.displayName)
            verify(computer.join, atLeastOnce()).mintNew()

            phone.send(chat)
            phone.outbox.flush()
            assertEquals(listOf(listOf("contact"), listOf("contact"), listOf("sent")), phone.frames)
            assertEquals(listOf(chat), computer.messagesOf)
        }
    }

    @Test
    fun `a linked phone, which may run 1_0, hears of a contact only once it is active`() = runTest {
        val tablet = Linked(this)
        val phone = Phone(tablet, this)
        phone.link("tablet", platform = "android")
        phone.outbox.flush()

        phone.scan()
        soon()
        assertEquals(emptyList<List<String>>(), phone.frames)

        phone.peerAccepts()
        soon()
        assertEquals(listOf("Ana" to ConversationStatus.ACTIVE), tablet.list)
    }

    @Test
    fun `a group made or joined on the phone is on the computer in seconds`() = runTest {
        val acts = listOf<Pair<String, suspend (Phone) -> Unit>>("Climbers" to { it.groups.createGroup("Climbers").getOrThrow() }, "Hikers" to { it.joinGroup() })
        for ((name, act) in acts) {
            val computer = Linked(this)
            val phone = Phone(computer, this)
            phone.link("now")
            phone.outbox.flush()

            act(phone)
            soon()

            assertEquals(listOf(name to ConversationStatus.ACTIVE), computer.list)
        }
    }

    @Test
    fun `a group made while another one is being sent leaves after it`() = runTest {
        val computer = Linked(this)
        val phone = Phone(computer, this)
        phone.link("now")
        phone.outbox.flush()
        phone.whileSending = {
            phone.whileSending = {}
            phone.joinGroup()
        }

        phone.groups.createGroup("Climbers").getOrThrow()
        soon()
        assertEquals(listOf("Climbers"), computer.list.map { it.first })
        soon()

        assertEquals(setOf("Climbers", "Hikers"), computer.list.map { it.first }.toSet())
    }

    @Test
    fun `at Maximum a new contact sends nothing and waits for the link of the pair, or for a connect where the pair is no mailbox`() = runTest {
        val turns = listOf<Pair<Boolean, suspend (Phone) -> Unit>>(
            true to { it.outbox.fromMailbox(PHONE_LINK, queuedBy = System.currentTimeMillis()) },
            false to { it.outbox.flush() },
        )
        for ((pairIsMailbox, turn) in turns) {
            val computer = Linked(this)
            val phone = Phone(computer, this, perChat, MailboxHold { pairIsMailbox && it == PHONE_LINK })
            phone.link("now")
            phone.outbox.flush()

            phone.scan()
            phone.peerAccepts()
            soon()
            assertEquals(emptyList<List<String>>(), phone.frames)

            turn(phone)
            runCurrent()
            assertEquals(listOf("Ana" to ConversationStatus.ACTIVE), computer.list)
        }
    }

    @Test
    fun `a chat made while the snapshot is read follows it, and one made before is left to it`() = runTest {
        for (linkedBefore in listOf(false, true)) {
            val computer = Linked(this)
            val phone = Phone(computer, this)
            phone.link("now", name = "")
            if (linkedBefore) phone.outbox.flush()
            phone.groups.createGroup("Climbers").getOrThrow()
            if (linkedBefore) soon()
            assertEquals(emptyList<List<String>>(), phone.frames)
            phone.link("now")

            val archive: LinkArchive = mock {
                onBlocking { createLink(any(), any(), any()) } doSuspendableAnswer {
                    phone.joinGroup()
                    soon()
                    it.getArgument<OutputStream>(0).write(1)
                    BackupResult.Success(BackupSummary(0L, 0L, 0, 0L))
                }
            }
            SnapshotSender(archive, OutboxSyncQueue(phone.outbox)).send("now") {}
            runCurrent()

            assertEquals("linked before: $linkedBefore", listOf("snapshot", "contact"), phone.frames.flatten())
            assertEquals(listOf("Hikers"), computer.list.map { it.first })
        }
    }

    @Test
    fun `a contact that comes ahead of the snapshot is not filed, which would keep the snapshot out`() = runTest {
        val computer = Linked(this)
        val phone = Phone(computer, this)
        phone.link("now")
        phone.outbox.flush()
        computer.awaitsSnapshot = true

        phone.groups.createGroup("Climbers").getOrThrow()
        soon()

        assertEquals(listOf(listOf("contact")), phone.frames)
        assertEquals(emptyList<Pair<String?, ConversationStatus>>(), computer.list)
    }
}

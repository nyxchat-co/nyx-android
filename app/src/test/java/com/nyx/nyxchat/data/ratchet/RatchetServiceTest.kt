package com.nyx.nyxchat.data.ratchet

import androidx.room.Room
import androidx.room.withTransaction
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.devices.Introductions
import com.nyx.nyxchat.data.devices.RatchetSpareSessions
import com.nyx.nyxchat.data.gcall.RatchetPairCipher
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.dao.GroupRingKeyDao
import com.nyx.nyxchat.data.local.database.entity.InboxJournalEntity
import com.nyx.nyxchat.data.local.database.entity.InboxState
import com.nyx.nyxchat.data.local.database.entity.RatchetSessionEntity
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.domain.backup.BackupOutdated
import com.nyx.nyxchat.domain.devices.AccountDevice
import com.nyx.nyxchat.domain.devices.LinkedDevices
import com.nyx.nyxchat.domain.devices.MainReplacedGuard
import com.nyx.nyxchat.domain.devices.PeerDevices
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.pay.PayFunding
import com.nyx.nyxchat.domain.repository.ControlOutboxRepository
import com.nyx.nyxchat.domain.repository.DeviceListsRepository
import com.nyx.nyxchat.domain.repository.MessageControlRepository
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.domain.whistle.MailboxHold
import com.nyx.nyxchat.domain.whistle.MailboxReach
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argThat
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

/**
 * The ratchet's tables and rules over a real in-memory database and [FakeRatchetCrypto]
 *: what is committed before a frame leaves, what a replay and a
 * duplicate do, how the failures settle, which `init`s are taken, and a group of three.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class RatchetServiceTest {

    private companion object {
        const val A = "did:peer:2.EzA"
        const val B = "did:peer:2.EzB"
        const val C = "did:peer:2.EzC"
        const val NOW = 1_800_000_000_000L
        const val DAY = 24L * 60 * 60 * 1000
        const val ROOT = "did:peer:2.our-root"
        const val HAVE_UNTIL = NOW - 5_000L
    }

    private val open = mutableListOf<TestAppDatabase>()

    private class MemoryGuard : MainReplacedGuard {
        private val state = MutableStateFlow(false)
        override val isReplaced: StateFlow<Boolean> = state

        override fun markReplaced() {
            state.value = true
        }

        override fun confirm() {
            state.value = false
        }
    }

    @After
    fun tearDown() = open.forEach { it.close() }

    /** One device: its database, its engine, and the peers it knows. */
    private inner class Device(
        name: String,
        known: Set<Pair<String, String>>,
        ours: Set<String> = emptySet(),
        var clock: Long = NOW,
        /** The linked devices of each peer root, and the signed list of our own linked devices an `init` carries. */
        val linked: Map<String, List<String>> = emptyMap(),
        val ownList: ByteArray? = null,
        /** The link DID of our main device, on a linked device: the pair `init` is taken on. */
        val mainLinkPeer: String? = null,
        /** The DIDs of ours that are mailboxes at Maximum. */
        val held: Set<String> = emptySet(),
        /** Those of them whose link is up. */
        val up: MutableSet<String> = mutableSetOf(),
        /** The chat whose contact moved away from the DID an `init` comes from. */
        val movedBack: RatchetPeerDirectory.MovedPeer? = null,
        /** Our root, by each DID of ours that root's own list names: on a linked device. */
        val namedBy: Map<String, String> = emptyMap(),
        /** The device DIDs that were removed. */
        val retired: Set<String> = emptySet(),
        /** On a linked device, what knows which contact can know it. */
        val introductions: Introductions? = null,
    ) {
        val chatLines: MessageControlRepository = mock()
        val database: TestAppDatabase
        val crypto = FakeRatchetCrypto(name)
        val sender: RatchetInitSender = mock()
        val messages: MessageRepository = mock()
        val control: ControlOutboxRepository = mock()
        val service: RatchetService
        val sessions: RatchetSessionsImpl
        val directory: RatchetPeerDirectory
        val lists: DeviceListsRepository = mock()
        val guard: MainReplacedGuard = MemoryGuard()
        var pairedAt = 0L
        var main = true

        /** The last frame before each long silence the directory was told of. */
        val returns = mutableListOf<Long>()

        /** What the directory was told of, in order. */
        val told = mutableListOf<String>()

        /** The pairs a frame named as the admin of a group. */
        val namedAdmin = mutableListOf<Pair<String, String>>()

        init {
            val direct = Executor { it.run() }
            database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(direct)
                .setTransactionExecutor(direct)
                .build()
            open += database
            directory = object : RatchetPeerDirectory {
                override suspend fun isKnownPeer(ourDid: String, peerDid: String) = (ourDid to peerDid) in known

                override suspend fun isRetired(did: String) = did in retired

                override suspend fun movedFrom(ourDid: String, formerDid: String) = movedBack

                override suspend fun isOurGroupDid(did: String) = did in ours

                override suspend fun allPeers() = known.map { RatchetPeerDirectory.RatchetPeer(it.first, it.second, pairedAt) }

                override suspend fun haveUntil(): Long? = HAVE_UNTIL

                override suspend fun ownList(ourDid: String): ByteArray? = ownList

                override suspend fun isMainLinkPeer(ourDid: String, peerDid: String) = peerDid == mainLinkPeer

                override suspend fun peerIsBack(ourDid: String, peerDid: String, previousAt: Long) {
                    returns += previousAt
                    told += "back"
                }

                override suspend fun namesUsAdmin(ourDid: String, peerDid: String) {
                    namedAdmin += ourDid to peerDid
                    told += "admin"
                }
            }
            val provider = object : RatchetCryptoProvider {
                override fun get(): RatchetCrypto = crypto

                override fun release() = Unit
            }
            val transaction = object : DatabaseTransactionRunner {
                override suspend fun <R> invoke(block: suspend () -> R): R = database.withTransaction { block() }
            }
            service = RatchetService(database.ratchetDao(), database.inboxJournalDao(), transaction, provider, directory, dagger.Lazy { sender }, { clock })
            kotlinx.coroutines.runBlocking {
                whenever(messages.pairsAwaitingSession()).thenReturn(emptyList())
                whenever(sender.canSendFrom(any())).thenReturn(true)
            }
            val peerDevices = object : PeerDevices {
                override suspend fun fanOut(roots: List<String>): Map<String, String> = roots.associateWith { it }

                override suspend fun linkedOf(root: String): List<String> = linked[root].orEmpty()

                override suspend fun rootOf(did: String): String = linked.entries.firstOrNull { did in it.value }?.key ?: did

                override suspend fun rootNaming(did: String): String? = namedBy[did]
            }
            sessions = RatchetSessionsImpl(
                dagger.Lazy { service }, dagger.Lazy { messages }, directory, dagger.Lazy { sender }, dagger.Lazy { control }, dagger.Lazy { chatLines }, peerDevices, dagger.Lazy { lists }, guard,
                object : LinkedDevices {
                    override fun observe() = kotlinx.coroutines.flow.emptyFlow<List<AccountDevice>>()

                    override suspend fun isMain() = main
                },
                dagger.Lazy { mock() },
                BackupOutdated.None,
                PayFunding.None,
                MailboxHold(linkUp = { it in up }) { it in held },
                { clock },
                introductions?.let { dagger.Lazy { it } },
            )
        }

        /** A frame of [type] in the pair's session, as [send] makes one. */
        suspend fun sendOf(our: String, peer: String, id: String, type: String, body: String): RatchetFrame {
            val ct = service.encrypt(our, peer, RatchetWire.innerBytes(id, type, body, clock))
            return RatchetFrame(our, peer, listOf(peer), ct, "digest-$id-${ct.size}-${String(ct).hashCode()}", clock / 1000)
        }

        suspend fun sessionBlob(our: String, peer: String): ByteArray? = database.ratchetDao().sessionsOf(our, peer).firstOrNull()?.session

        suspend fun send(our: String, peer: String, id: String, text: String): RatchetFrame {
            val inner = RatchetWire.innerBytes(id, CHAT, text, clock)
            val ct = service.encrypt(our, peer, inner)
            return RatchetFrame(our, peer, listOf(peer), ct, "digest-$id-${ct.size}-${String(ct).hashCode()}", clock / 1000)
        }

        suspend fun receive(frame: RatchetFrame, digest: String = frame.frameDigest, at: Long = clock): ReceiveOutcome = service.receive(
            frame = RatchetFrame(frame.peerDid, frame.ourDid, listOf(frame.peerDid), frame.ct, digest, at / 1000),
            candidate = InboxJournalEntity(digest, frame.ourDid, "outer-$digest", null, InboxState.PENDING.name, 0, at),
        ) { inner -> """{"id":"${inner.id}","body":"${inner.body}"}""" }
    }

    private val CHAT = "https://example.org/protocols/basic/1.0/message"

    /** [a] holds [b]'s bundle: a session from a to b whose first frame is the pre-key message. */
    private suspend fun pair(a: Device, b: Device) {
        val bundle = b.service.mintBundle(B)
        assertTrue(a.service.startOutbound(A, B, bundle))
    }

    private fun admitted(outcome: ReceiveOutcome): InboxJournalEntity {
        assertTrue("expected Admitted, was $outcome", outcome is ReceiveOutcome.Admitted)
        return (outcome as ReceiveOutcome.Admitted).admission.row
    }

    private fun dropped(outcome: ReceiveOutcome): DropReason {
        assertTrue("expected Dropped, was $outcome", outcome is ReceiveOutcome.Dropped)
        return (outcome as ReceiveOutcome.Dropped).reason
    }

    // send

    @Test
    fun `a frame that names us as the group's admin is told to the directory, and one that does not is not`() = runTest {
        val a = Device("a", setOf(A to B))
        val b = Device("b", setOf(B to A))
        pair(a, b)
        b.receive(a.send(A, B, "11111111-1111-4111-8111-111111111111", "hello"))
        assertTrue(b.namedAdmin.isEmpty())

        val ct = a.service.encrypt(A, B, RatchetWire.innerBytes("22222222-2222-4222-8222-222222222222", CHAT, "hello", a.clock, adm = true))
        b.clock = NOW + 60L * 24 * 60 * 60 * 1000
        b.receive(RatchetFrame(A, B, listOf(B), ct, "digest-marked", a.clock / 1000))

        assertEquals(listOf(B to A), b.namedAdmin)
        // The mark first: what the sender's return owes them depends on it
        assertEquals(listOf("admin", "back"), b.told)
    }

    @Test
    fun `a pack with no session throws and writes nothing`() = runTest {
        val a = Device("a", setOf(A to B))
        try {
            a.service.encrypt(A, B, "x".toByteArray())
            fail("expected RatchetNoSessionException")
        } catch (e: RatchetNoSessionException) {
            assertNull(a.sessionBlob(A, B))
        }
    }

    @Test
    fun `the session blob is committed before the frame is handed on, so a kill after it never reuses a key`() = runTest {
        val a = Device("a", setOf(A to B))
        val b = Device("b", setOf(B to A))
        pair(a, b)

        val first = a.service.encrypt(A, B, "one".toByteArray())
        // The process dies here, after the commit and before the frame is packed or sent: what the
        // database holds is the state that made the frame, so the next frame cannot reuse its key
        val afterFirst = a.sessionBlob(A, B)
        val second = a.service.encrypt(A, B, "two".toByteArray())

        assertTrue(String(first).contains("|0|"))
        assertTrue("the second frame uses the next key", String(second).contains("|1|"))
        assertFalse(afterFirst.contentEquals(a.sessionBlob(A, B)))
    }

    // receive

    @Test
    fun `a pre-key message opens a session, pins the sender's identity key and is admitted under the inner id`() = runTest {
        val a = Device("a", setOf(A to B))
        val b = Device("b", setOf(B to A))
        pair(a, b)
        val frame = a.send(A, B, "11111111-1111-4111-8111-111111111111", "hello")

        val row = admitted(b.receive(frame))

        assertEquals("11111111-1111-4111-8111-111111111111", row.messageId)
        assertEquals("""{"id":"11111111-1111-4111-8111-111111111111","body":"hello"}""", row.payload)
        assertTrue(b.service.hasSession(B, A))
        assertNotNull(b.database.ratchetDao().getPeer(B, A)?.peerIk)
    }

    @Test
    fun `a frame already in the journal is never decrypted twice`() = runTest {
        val a = Device("a", setOf(A to B))
        val b = Device("b", setOf(B to A))
        pair(a, b)
        val frame = a.send(A, B, "22222222-2222-4222-8222-222222222222", "hello")
        admitted(b.receive(frame))
        val calls = b.crypto.decryptCalls.get()

        // The mediator redelivers the same frame: same digest
        val again = admitted(b.receive(frame))

        assertEquals("22222222-2222-4222-8222-222222222222", again.messageId)
        assertEquals(calls, b.crypto.decryptCalls.get())
    }

    @Test
    fun `a replay of a spent key under another digest is dropped as a duplicate and asks for no reset`() = runTest {
        val a = Device("a", setOf(A to B))
        val b = Device("b", setOf(B to A))
        pair(a, b)
        val frame = a.send(A, B, "33333333-3333-4333-8333-333333333333", "hello")
        admitted(b.receive(frame))

        val outcome = b.receive(frame, digest = "another-digest")

        assertEquals(DropReason.DUPLICATE, dropped(outcome))
        verify(b.sender, never()).send(any(), any(), any(), any())
    }

    @Test
    fun `a frame that no session opens is dropped and a failed init is asked for`() = runTest {
        val a = Device("a", setOf(A to B))
        val b = Device("b", setOf(B to A))
        pair(a, b)
        admitted(b.receive(a.send(A, B, "44444444-4444-4444-8444-444444444444", "one")))
        // B lost the state of its session, so what A sends next names a session B does not have
        b.database.ratchetDao().deleteSessionsOf(B, A)
        b.database.ratchetDao().putSession(
            b.database.ratchetDao().let { _ ->
                com.nyx.nyxchat.data.local.database.entity.RatchetSessionEntity(
                    "other-session",
                    B,
                    A,
                    b.crypto.startOutbound(b.crypto.newAccount(), ByteArray(32), ByteArray(32), FakeRatchetCrypto.kemFor(ByteArray(32)), FakeRatchetCrypto.capsFor(ByteArray(32))).let { it },
                    NOW,
                    0,
                )
            },
        )
        val frame = a.send(A, B, "55555555-5555-4555-8555-555555555555", "two")

        val outcome = b.receive(frame)

        assertEquals(DropReason.RESET_REQUESTED, dropped(outcome))
        verify(b.sender).send(eq(B), eq(A), eq(InitReason.FAILED), eq(null))
    }

    @Test
    fun `starting the outbound session again for the same bundle keeps the one session`() = runTest {
        val a = Device("a", setOf(A to B))
        val b = Device("b", setOf(B to A))
        val bundle = b.service.mintBundle(B)
        assertTrue(a.service.startOutbound(A, B, bundle))

        assertFalse(a.service.startOutbound(A, B, bundle))

        assertEquals(1, a.database.ratchetDao().sessionCount(A, B))
    }

    @Test
    fun `a frame sent before our newest session is dropped silently`() = runTest {
        val a = Device("a", setOf(A to B))
        val b = Device("b", setOf(B to A), clock = NOW + 10_000)
        pair(a, b)
        val old = a.send(A, B, "66666666-6666-4666-8666-666666666666", "old")
        admitted(b.receive(a.send(A, B, "77777777-7777-4777-8777-777777777777", "first")))
        // A reset made a newer session on B; the frame sent before it names the old one
        b.database.ratchetDao().deleteSessionsOf(B, A)
        b.service.startOutbound(B, A, a.service.mintBundle(A))

        val outcome = b.receive(old, at = NOW - 5_000)

        assertEquals(DropReason.STALE, dropped(outcome))
        verify(b.sender, never()).send(any(), any(), any(), any())
    }

    @Test
    fun `a pre-key message under another identity key than the pinned one is refused`() = runTest {
        val a = Device("a", setOf(A to B))
        val b = Device("b", setOf(B to A))
        val impostor = Device("x", setOf(A to B))
        pair(a, b)
        admitted(b.receive(a.send(A, B, "88888888-8888-4888-8888-888888888888", "hello")))
        // The same DID, a different account: B holds A's identity key and mints another one-time key for it
        val bundle = b.service.mintBundle(B)
        impostor.service.startOutbound(A, B, bundle)
        val forged = impostor.send(A, B, "99999999-9999-4999-8999-999999999999", "hello")

        val outcome = b.receive(forged)

        assertEquals(DropReason.MISMATCHED_IDENTITY_KEY, dropped(outcome))
        verify(b.sender, never()).send(any(), any(), any(), any())
    }

    /** The row count of every table an init must leave alone. */
    private fun tableSizes(device: Device): Map<String, Int> = listOf("messages", "conversations", "message_recipients", "inbox_journal").associateWith { table ->
        device.database.openHelper.writableDatabase.query("SELECT COUNT(*) FROM $table").use { cursor ->
            cursor.moveToFirst()
            cursor.getInt(0)
        }
    }

    // init

    private fun init(reason: String, bundle: com.nyx.nyxchat.domain.model.PeerBundle, haveUntil: Long? = null) = bundle.encoded()
        .put("reason", reason)
        .apply { if (haveUntil != null) put("have_until", haveUntil) }

    @Test
    fun `the first frame after a silence longer than the mediator keeps one is reported once, an init's too`() = runTest {
        val a = Device("a", setOf(A to B))
        val b = Device("b", setOf(B to A))
        pair(a, b)
        admitted(b.receive(a.send(A, B, "11111111-1111-4111-8111-111111111111", "hello")))
        val day = 24L * 60 * 60 * 1000

        b.clock = NOW + 28 * day
        admitted(b.receive(a.send(A, B, "22222222-2222-4222-8222-222222222222", "still here")))
        assertEquals(emptyList<Long>(), b.returns)

        b.clock = NOW + 60 * day
        admitted(b.receive(a.send(A, B, "33333333-3333-4333-8333-333333333333", "back")))
        admitted(b.receive(a.send(A, B, "44444444-4444-4444-8444-444444444444", "and again")))
        assertEquals(listOf(NOW + 28 * day), b.returns)

        b.clock = NOW + 95 * day
        b.service.acceptInit(B, A, b.clock / 1000, init("restored", Device("a2", setOf(A to B)).service.mintBundle(A)))
        assertEquals(listOf(NOW + 28 * day, NOW + 60 * day), b.returns)
    }

    @Test
    fun `a removed device gets no record back, from its init or from one of ours`() = runTest {
        val a = Device("a", setOf(A to B))
        // Judged a peer before the write, as when a removal runs in between
        val b = Device("b", setOf(B to A), retired = setOf(A))

        assertEquals(InitOutcome.REFUSED_UNKNOWN_PEER, b.service.acceptInit(B, A, NOW / 1000, init("new", a.service.mintBundle(A))))
        assertNull(b.service.buildInit(B, A, InitReason.FAILED))

        assertNull(b.database.ratchetDao().getPeer(B, A))
        assertFalse(b.service.hasSession(B, A))
    }

    @Test
    fun `an init from the pinned peer replaces the sessions and is taken silently`() = runTest {
        val a = Device("a", setOf(A to B))
        val b = Device("b", setOf(B to A))
        pair(a, b)
        admitted(b.receive(a.send(A, B, "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa", "hello")))
        val pinned = b.database.ratchetDao().getPeer(B, A)?.peerIk
        val before = tableSizes(b)
        // A was restored: new account, new bundle, `init {restored}`
        val restoredA = Device("a2", setOf(A to B))
        val bundle = restoredA.service.mintBundle(A)

        val outcome = b.service.acceptInit(B, A, NOW / 1000 + 1, init("restored", bundle, haveUntil = 123))

        assertEquals(InitOutcome.ACCEPTED_NEW_DEVICE, outcome)
        val peer = b.database.ratchetDao().getPeer(B, A)
        assertArrayEquals(bundle.ik, peer?.peerIk)
        assertFalse("the identity key changed through the init", pinned.contentEquals(peer?.peerIk))
        assertEquals(1, b.database.ratchetDao().sessionCount(B, A))
        // The session owes the sender a first frame and the resend, from the database, not from an event
        val owed = b.service.owedOf(B, A)!!
        assertTrue(owed.hello)
        assertTrue(owed.resend)
        assertEquals(123L, owed.haveUntil)
        // Taken silently, nothing but the sessions: no message (so no system line or failed copy), no
        // conversation, no recipient row, and no journal row beyond the pre-key frame taken before it
        assertEquals(before, tableSizes(b))
        assertEquals(0, tableSizes(b).getValue("messages"))
    }

    @Test
    fun `a failed init that pins another identity key is a new device, runs the hook and owes no resend`() = runTest {
        val a = Device("a", setOf(A to B))
        val b = Device("b", setOf(B to A))
        pair(a, b)
        admitted(b.receive(a.send(A, B, "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa", "hello")))
        val bundle = Device("a2", setOf(A to B)).service.mintBundle(A)
        var hooked = 0

        val outcome = b.service.acceptInit(B, A, NOW / 1000 + 1, init("failed", bundle, haveUntil = 0)) { _, _ -> hooked++ }

        assertEquals(InitOutcome.ACCEPTED_NEW_DEVICE, outcome)
        assertEquals(1, hooked)
        assertArrayEquals(bundle.ik, b.database.ratchetDao().getPeer(B, A)?.peerIk)
        val owed = b.service.owedOf(B, A)!!
        assertTrue(owed.hello)
        assertFalse(owed.resend)
        assertNull(owed.haveUntil)
    }

    private fun initMessage(from: String, to: String, body: JSONObject) = JSONObject()
        .put("type", RatchetWire.TYPE_INIT)
        .put("from", from)
        .put("to", org.json.JSONArray().put(to))
        .put("created_time", NOW / 1000 + 1)
        .put("body", body)
        .toString()

    @Test
    fun `the restored line of a chat that moved back goes to that chat, whatever chat the sender's DID names`() = runTest {
        val b = Device("b", emptySet(), movedBack = RatchetPeerDirectory.MovedPeer("chat-moved", "did:peer:2.EzMoved", NOW - 1_000))
        val other: Conversation = mock {
            on { id }.thenReturn("chat-other")
            on { type }.thenReturn(ConversationType.DIRECT)
        }
        whenever(b.messages.findConversationByParticipantDid(A)).thenReturn(other)

        b.sessions.handleInit(initMessage(A, B, init("restored", Device("a2", setOf(A to B)).service.mintBundle(A))))

        verify(b.chatLines).applyDeviceRestored("chat-moved")
        verify(b.chatLines, never()).applyDeviceRestored("chat-other")
    }

    private val list = ByteArray(40) { it.toByte() }

    /** [b] holds a session with [a] and pinned its key; the init of a restored [a], with the list [carried] when there is one. */
    private suspend fun restoredInit(b: Device, carried: ByteArray?): String {
        val a = Device("a", setOf(A to B))
        pair(a, b)
        admitted(b.receive(a.send(A, B, "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa", "hello")))
        val body = init("restored", Device("a2", setOf(A to B)).service.mintBundle(A), haveUntil = 0)
        if (carried != null) RatchetWire.putDevicesOfInit(body, carried)
        return initMessage(A, B, body)
    }

    @Test
    fun `an init with another identity key starts a list generation of its root with the list it carries, a group member's root included`() = runTest {
        val b = Device("b", setOf(B to A))
        val message = restoredInit(b, list)

        b.sessions.handleInit(message)

        verify(b.lists).startGeneration(eq(B), eq(A), argThat { this != null && contentEquals(list) })
    }

    @Test
    fun `a generation starts with no list when the init carries none`() = runTest {
        val b = Device("b", setOf(B to A))
        val message = restoredInit(b, null)

        b.sessions.handleInit(message)

        verify(b.lists).startGeneration(B, A, null)
    }

    @Test
    fun `an init with the pinned identity key changes no list whatever it carries`() = runTest {
        val a = Device("a", setOf(A to B))
        val b = Device("b", setOf(B to A))
        pair(a, b)
        admitted(b.receive(a.send(A, B, "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa", "hello")))
        // The same account again: the same identity key, a new one-time key
        val body = init("failed", a.service.mintBundle(A)).also { RatchetWire.putDevicesOfInit(it, list) }

        b.sessions.handleInit(initMessage(A, B, body))

        assertTrue(b.service.hasSession(B, A))
        verifyNoInteractions(b.lists)
    }

    @Test
    fun `a new identity key of a linked device starts no generation, its list pins its keys`() = runTest {
        val b = Device("b", setOf(B to A), linked = mapOf("did:peer:2.EzRoot" to listOf(A)))
        val message = restoredInit(b, list)

        b.sessions.handleInit(message)

        verifyNoInteractions(b.lists)
    }

    @Test
    fun `a new identity key of the main device on the link pair shuts the pair and starts no generation`() = runTest {
        val b = Device("b", setOf(B to A), mainLinkPeer = A)
        val message = restoredInit(b, null)

        b.sessions.handleInit(message)

        assertTrue(b.guard.isReplaced.value)
        verifyNoInteractions(b.lists)
    }

    @Test
    fun `an init from a root with linked devices carries its list, and one of a single-device account has no devices member`() = runTest {
        val withDevices = Device("a", setOf(A to B), ownList = list)
        val alone = Device("a", setOf(A to B))

        val carried = bodyOf(withDevices.service.buildInit(A, B, InitReason.RESTORED, HAVE_UNTIL)!!)
        val plain = bodyOf(alone.service.buildInit(A, B, InitReason.RESTORED, HAVE_UNTIL)!!)

        assertArrayEquals(list, RatchetWire.devicesOfInit(carried))
        assertEquals(setOf("ik", "otk", "kem", "caps", "reason", "have_until"), plain.keys().asSequence().toSet())
    }

    @Test
    fun `the restore pass sends the init to every listed device of a peer as well`() = runTest {
        val devices = listOf("did:peer:2.EzC1", "did:peer:2.EzC2")
        val d = Device("d", setOf(B to C), linked = mapOf(C to devices))

        d.sessions.announceRestored()

        verify(d.sender).send(B, C, InitReason.RESTORED, HAVE_UNTIL)
        for (device in devices) verify(d.sender).send(B, device, InitReason.RESTORED, HAVE_UNTIL)
    }

    @Test
    fun `a frame that does not open leaves what the step before it wrote undone, and one that opens keeps it`() = runTest {
        val a = Device("a", setOf(A to B))
        val b = Device("b", setOf(B to A))
        pair(a, b)
        val stale = a.send(A, B, "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa", "hello")
        val marker = com.nyx.nyxchat.data.local.database.entity.DeviceListEntity(A, own = false, version = 1, tag = "t", blob = ByteArray(1))
        val garbage = RatchetFrame(B, A, listOf(B), "MSG|nothing|0|x".toByteArray(), "digest-bad", NOW / 1000)
        val candidate = { digest: String -> InboxJournalEntity(digest, B, "outer-$digest", null, InboxState.PENDING.name, 0, NOW) }

        val refused = b.service.receive(garbage, candidate("digest-bad"), beforeOpen = {
            b.database.deviceDao().putList(marker)
            true
        }) { "{}" }
        assertEquals(DropReason.RESET_REQUESTED, dropped(refused))
        assertNull(b.database.deviceDao().getList(A))

        val retired = b.service.receive(garbage, candidate("digest-bad2"), beforeOpen = { false }) { "{}" }
        assertEquals(DropReason.RETIRED_DEVICE, dropped(retired))

        val opened = b.service.receive(
            RatchetFrame(B, A, listOf(B), stale.ct, "digest-good", NOW / 1000),
            candidate("digest-good"),
            beforeOpen = {
                b.database.deviceDao().putList(marker)
                true
            },
        ) { inner -> """{"id":"${inner.id}"}""" }
        admitted(opened)
        assertNotNull(b.database.deviceDao().getList(A))
    }

    @Test
    fun `a failed init on the pinned identity key is taken silently and owes the resend`() = runTest {
        val a = Device("a", setOf(A to B))
        val b = Device("b", setOf(B to A))
        pair(a, b)
        admitted(b.receive(a.send(A, B, "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa", "hello")))
        val bundle = a.service.mintBundle(A)
        var hooked = 0

        val outcome = b.service.acceptInit(B, A, NOW / 1000 + 1, init("failed", bundle)) { _, _ -> hooked++ }

        assertEquals(InitOutcome.ACCEPTED, outcome)
        assertEquals(0, hooked)
        assertTrue(b.service.owedOf(B, A)!!.resend)
    }

    @Test
    fun `a rebind moves the pair to the new peer, which then owes its first frame and a resend`() = runTest {
        val a = Device("a", setOf(A to B))
        val b = Device("b", setOf(B to A))
        val c = Device("c", setOf(C to A))
        pair(a, b)
        admitted(b.receive(a.send(A, B, "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa", "hello")))
        admitted(a.receive(b.send(B, A, "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb", "reply")))
        // A pair of A with someone else, which the rebind has no business with
        val other = Device("other", setOf("did:peer:2.EzOther" to A))
        a.service.startOutbound(A, "did:peer:2.EzOther", other.service.mintBundle("did:peer:2.EzOther"))
        val bundle = c.service.mintBundle(C)

        assertTrue(a.service.rebindPeer(A, B, C, bundle))

        assertEquals(0, a.database.ratchetDao().sessionCount(A, B))
        assertNull(a.database.ratchetDao().getPeer(A, B))
        assertEquals(1, a.database.ratchetDao().sessionCount(A, C))
        assertArrayEquals(bundle.ik, a.database.ratchetDao().getPeer(A, C)?.peerIk)
        val owed = a.service.owedOf(A, C)!!
        assertTrue(owed.hello)
        assertTrue(owed.resend)
        assertNull("no cut-off: everything not delivered is owed", owed.haveUntil)
        assertNull("the old peer owes nothing", a.service.owedOf(A, B))
        assertEquals(1, a.database.ratchetDao().sessionCount(A, "did:peer:2.EzOther"))
        assertFalse(a.service.hasSession(A, B))
    }

    @Test
    fun `the first frame after a rebind is a pre-key message the new peer opens in a lineage of its own`() = runTest {
        val a = Device("a", setOf(A to B))
        val b = Device("b", setOf(B to A))
        val c = Device("c", setOf(C to A))
        pair(a, b)
        admitted(b.receive(a.send(A, B, "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa", "hello")))
        a.service.rebindPeer(A, B, C, c.service.mintBundle(C))

        val hello = a.sendOf(A, C, "cccccccc-cccc-4ccc-8ccc-cccccccccccc", RatchetWire.TYPE_HELLO, "{}")

        admitted(c.receive(hello))
        assertTrue(c.service.hasSession(C, A))
        // The old peer cannot open it: it holds a session of the old lineage only
        assertEquals(DropReason.RESET_REQUESTED, dropped(b.receive(RatchetFrame(A, B, listOf(B), hello.ct, "to-b", NOW / 1000))))
    }

    @Test
    fun `a rebind taken a second time keeps the new session and owes nothing twice`() = runTest {
        val a = Device("a", setOf(A to B))
        val b = Device("b", setOf(B to A))
        val c = Device("c", setOf(C to A))
        pair(a, b)
        val bundle = c.service.mintBundle(C)
        assertTrue(a.service.rebindPeer(A, B, C, bundle))
        val session = a.sessionBlob(A, C)
        a.service.helloDone(A, C)
        a.service.resendDone(A, C)

        assertFalse(a.service.rebindPeer(A, B, C, bundle))

        assertArrayEquals(session, a.sessionBlob(A, C))
        assertEquals(1, a.database.ratchetDao().sessionCount(A, C))
        assertNull("a hello that was sent is not owed again", a.service.owedOf(A, C))
    }

    @Test
    fun `a rebind that cannot start the new session leaves the old pair as it was`() = runTest {
        val a = Device("a", setOf(A to B))
        val b = Device("b", setOf(B to A))
        val c = Device("c", setOf(C to A))
        pair(a, b)
        admitted(b.receive(a.send(A, B, "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa", "hello")))
        val bundle = c.service.mintBundle(C)
        val before = a.sessionBlob(A, B)
        val peerBefore = a.database.ratchetDao().getPeer(A, B)
        a.crypto.failStartOutbound = IllegalStateException("the engine refused the bundle")

        try {
            a.service.rebindPeer(A, B, C, bundle)
            fail("expected the rebind to fail")
        } catch (e: IllegalStateException) {
            // expected
        }

        assertArrayEquals("the old session is still there, unchanged", before, a.sessionBlob(A, B))
        assertEquals(1, a.database.ratchetDao().sessionCount(A, B))
        assertEquals(peerBefore, a.database.ratchetDao().getPeer(A, B))
        assertEquals(0, a.database.ratchetDao().sessionCount(A, C))
        assertNull(a.database.ratchetDao().getPeer(A, C))
        // And it still sends on the old session
        assertTrue(a.service.hasSession(A, B))
    }

    @Test
    fun `a rebind announces its session only after the transaction committed, and a refused one announces nothing`() = runTest {
        val a = Device("a", setOf(A to B))
        val b = Device("b", setOf(B to A))
        val c = Device("c", setOf(C to A))
        pair(a, b)
        val announced = mutableListOf<Pair<String, String>>()
        val seenWithSession = kotlinx.coroutines.CompletableDeferred<Boolean>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            a.service.sessionReady.collect {
                announced += it.ourDid to it.peerDid
                if (!seenWithSession.isCompleted) seenWithSession.complete(a.service.hasSession(A, C) && !a.service.hasSession(A, B))
            }
        }
        val bundle = c.service.mintBundle(C)

        a.service.rebindPeer(A, B, C, bundle)
        a.service.rebindPeer(A, B, C, bundle)

        assertTrue(seenWithSession.await())
        assertEquals("the second, no-op rebind announces nothing", listOf(A to C), announced)
    }

    @Test
    fun `a rebind runs the caller's writes in its transaction, and what they throw undoes the move and announces nothing`() = runTest {
        val a = Device("a", setOf(A to B))
        val b = Device("b", setOf(B to A))
        val c = Device("c", setOf(C to A))
        pair(a, b)
        val announced = mutableListOf<Pair<String, String>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            a.service.sessionReady.collect { announced += it.ourDid to it.peerDid }
        }
        val bundle = c.service.mintBundle(C)
        val before = a.sessionBlob(A, B)
        var sawMovedPair = false

        try {
            a.service.rebindPeer(A, B, C, bundle) {
                sawMovedPair = a.service.hasSession(A, C) && !a.service.hasSession(A, B)
                throw IllegalStateException("the caller's write failed")
            }
            fail("expected the rebind to fail")
        } catch (e: IllegalStateException) {
            // expected
        }
        runCurrent()

        assertTrue("the block saw the pair already moved", sawMovedPair)
        assertArrayEquals("the old session is back as it was", before, a.sessionBlob(A, B))
        assertEquals(0, a.database.ratchetDao().sessionCount(A, C))
        assertNull(a.database.ratchetDao().getPeer(A, C))
        assertTrue(announced.isEmpty())

        // Taken again with a block that holds, it applies and is announced once
        assertTrue(a.service.rebindPeer(A, B, C, bundle) {})
        runCurrent()
        assertEquals(listOf(A to C), announced)
    }

    @Test
    fun `the caller's writes of a rebind run once more on a replay that finds the pair moved`() = runTest {
        val a = Device("a", setOf(A to B))
        val b = Device("b", setOf(B to A))
        val c = Device("c", setOf(C to A))
        pair(a, b)
        val bundle = c.service.mintBundle(C)
        var runs = 0

        assertTrue(a.service.rebindPeer(A, B, C, bundle) { runs++ })
        assertFalse(a.service.rebindPeer(A, B, C, bundle) { runs++ })

        assertEquals(2, runs)
    }

    @Test
    fun `an init whose bundle the engine refuses is refused as malformed once, and any other engine failure is not swallowed`() = runTest {
        val b = Device("b", setOf(B to A))
        val bundle = Device("a", setOf(A to B)).service.mintBundle(A)

        for (failure in listOf(RatchetFailure.MALFORMED, RatchetFailure.NON_CONTRIBUTORY_KEY)) {
            b.crypto.failStartOutbound = RatchetCryptoException(failure)
            assertEquals(InitOutcome.REFUSED_MALFORMED, b.service.acceptInit(B, A, NOW / 1000 + 5, init("new", bundle)))
        }
        b.crypto.failStartOutbound = RatchetCryptoException(RatchetFailure.BAD_PICKLE)
        try {
            b.service.acceptInit(B, A, NOW / 1000 + 5, init("new", bundle))
            fail("a failure that may pass is not a refusal")
        } catch (expected: RatchetCryptoException) {
            assertEquals(RatchetFailure.BAD_PICKLE, expected.failure)
        }
        b.crypto.failStartOutbound = null
        assertEquals(InitOutcome.ACCEPTED, b.service.acceptInit(B, A, NOW / 1000 + 5, init("new", bundle)))
    }

    @Test
    fun `an init from a DID that is not a peer is refused, and so is one older than the last or than 30 days`() = runTest {
        val b = Device("b", setOf(B to A))
        val stranger = Device("s", setOf(C to B)).service.mintBundle(C)
        val bundle = Device("a", setOf(A to B)).service.mintBundle(A)

        assertEquals(InitOutcome.REFUSED_UNKNOWN_PEER, b.service.acceptInit(B, C, NOW / 1000, init("new", stranger)))
        // A version-1 bundle, with no ML-KEM key, starts nothing
        assertEquals(InitOutcome.REFUSED_MALFORMED, b.service.acceptInit(B, A, NOW / 1000 + 5, init("new", bundle).also { it.remove("kem") }))
        assertEquals(InitOutcome.ACCEPTED, b.service.acceptInit(B, A, NOW / 1000 + 5, init("new", bundle)))
        // A replayed or older init cannot move the pinned key back
        assertEquals(InitOutcome.REFUSED_STALE, b.service.acceptInit(B, A, NOW / 1000 + 5, init("restored", bundle)))
        assertEquals(InitOutcome.REFUSED_STALE, b.service.acceptInit(B, A, NOW / 1000 + 4, init("restored", bundle)))
        val old = (NOW - 31L * 24 * 3600 * 1000) / 1000
        assertEquals(InitOutcome.REFUSED_STALE, b.service.acceptInit(B, A, old, init("restored", bundle)))
    }

    @Test
    fun `an init is taken from a peer once per ten minutes whatever its reason, and again after`() = runTest {
        val b = Device("b", setOf(B to A))
        val bundle = Device("a", setOf(A to B)).service.mintBundle(A)

        assertEquals(InitOutcome.ACCEPTED, b.service.acceptInit(B, A, NOW / 1000 + 1, init("failed", bundle)))
        assertEquals(InitOutcome.REFUSED_RATE_LIMITED, b.service.acceptInit(B, A, NOW / 1000 + 2, init("failed", bundle)))
        assertEquals(InitOutcome.REFUSED_RATE_LIMITED, b.service.acceptInit(B, A, NOW / 1000 + 3, init("restored", bundle)))
        b.clock += AppConstants.Ratchet.INIT_FAILED_MIN_INTERVAL_MS + 1
        assertEquals(InitOutcome.ACCEPTED, b.service.acceptInit(B, A, NOW / 1000 + 4, init("restored", bundle)))
    }

    @Test
    fun `an init from a group DID no roster lists yet is held and applied once the roster lists it`() = runTest {
        val known = mutableSetOf<Pair<String, String>>()
        val b = Device("b", known, ours = setOf(B))
        val bundle = Device("a", setOf(A to B)).service.mintBundle(A)

        assertEquals(InitOutcome.HELD, b.service.acceptInit(B, A, NOW / 1000, init("new", bundle)))
        assertFalse(b.service.hasSession(B, A))

        known += B to A
        b.service.recheckHeldInits(B)

        assertTrue(b.service.hasSession(B, A))
    }

    // group of three

    @Test
    fun `a group of three runs three independent pairwise sessions`() = runTest {
        val da = Device("a", setOf(A to B, A to C))
        val db = Device("b", setOf(B to A, B to C))
        val dc = Device("c", setOf(C to A, C to B))
        // The smaller group DID of each pair starts the session from the bundle of the larger one
        db.service.startOutbound(B, A, da.service.mintBundle(A))
        dc.service.startOutbound(C, A, da.service.mintBundle(A))
        dc.service.startOutbound(C, B, db.service.mintBundle(B))

        val fromB = db.send(B, A, "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb", "from b")
        val fromC = dc.send(C, A, "cccccccc-cccc-4ccc-8ccc-cccccccccccc", "from c")
        val betweenBC = dc.send(C, B, "dddddddd-dddd-4ddd-8ddd-dddddddddddd", "c to b")

        assertEquals("bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb", admitted(da.receive(fromB)).messageId)
        assertEquals("cccccccc-cccc-4ccc-8ccc-cccccccccccc", admitted(da.receive(fromC)).messageId)
        assertEquals("dddddddd-dddd-4ddd-8ddd-dddddddddddd", admitted(db.receive(betweenBC)).messageId)
        // Each pair holds its own session
        assertEquals(1, da.database.ratchetDao().sessionCount(A, B))
        assertEquals(1, da.database.ratchetDao().sessionCount(A, C))
        assertEquals(1, db.database.ratchetDao().sessionCount(B, C))
        // A reply goes back on the session the pre-key message made
        admitted(db.receive(da.send(A, B, "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee", "reply")))
    }

    // owed work

    private fun bodyOf(envelope: String): JSONObject = JSONObject(envelope).getJSONObject("body")

    /** [a] asks [b] for a session, [b] takes it, and [a] receives the first frame of it: both sides have a session. */
    private suspend fun establish(a: Device, b: Device) {
        val envelope = a.service.buildInit(A, B, InitReason.NEW)!!
        assertEquals(InitOutcome.ACCEPTED, b.service.acceptInit(B, A, NOW / 1000 + 1, bodyOf(envelope)))
        admitted(a.receive(b.send(B, A, "01010101-0101-4101-8101-010101010101", "from b")))
        admitted(b.receive(a.send(A, B, "02020202-0202-4202-8202-020202020202", "from a")))
    }

    @Test
    fun `the side that asked for a reset owes the resend once the answer arrives, from the database`() = runTest {
        val a = Device("a", setOf(A to B))
        val b = Device("b", setOf(B to A))
        val envelope = a.service.buildInit(A, B, InitReason.FAILED)!!
        b.service.acceptInit(B, A, NOW / 1000 + 1, bodyOf(envelope))

        // The answer is a pre-key message; no collector of the nudge was ever there
        admitted(a.receive(b.send(B, A, "03030303-0303-4303-8303-030303030303", "answer")))

        val owed = a.service.owedWork().single()
        assertTrue(owed.resend)
        assertFalse(owed.hello)
        a.service.resendDone(A, B)
        assertTrue(a.service.owedWork().isEmpty())
    }

    @Test
    fun `a session made by a pre-key message announces itself only after its transaction committed`() = runTest {
        val a = Device("a", setOf(A to B))
        val b = Device("b", setOf(B to A))
        pair(a, b)
        val seenWithSession = kotlinx.coroutines.CompletableDeferred<Boolean>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            b.service.sessionReady.first()
            seenWithSession.complete(b.service.hasSession(B, A))
        }

        admitted(b.receive(a.send(A, B, "04040404-0404-4404-8404-040404040404", "hello")))

        assertTrue(seenWithSession.await())
    }

    @Test
    fun `a hello gives the sender of an init its session, and the acceptor stops owing it once it is sent`() = runTest {
        val a = Device("a", setOf(A to B))
        val b = Device("b", setOf(B to A))
        val envelope = a.service.buildInit(A, B, InitReason.NEW)!!
        b.service.acceptInit(B, A, NOW / 1000 + 1, bodyOf(envelope))
        assertTrue(b.service.owedOf(B, A)!!.hello)
        assertFalse("the sender of the init has no session yet", a.service.hasSession(A, B))

        val outcome = a.receive(b.sendOf(B, A, "05050505-0505-4505-8505-050505050505", RatchetWire.TYPE_HELLO, "{}"))

        admitted(outcome)
        assertTrue(a.service.hasSession(A, B))
        b.service.helloDone(B, A)
        assertNull(b.service.owedOf(B, A))
    }

    @Test
    fun `an init accepted with nothing queued still gives the initiator a session, and its waiting message leaves`() = runTest {
        val a = Device("a", setOf(A to B))
        val b = Device("b", setOf(B to A))
        val envelope = a.service.buildInit(A, B, InitReason.NEW)!!
        // What waits at the initiator, and nothing at the acceptor
        whenever(a.messages.pairsAwaitingSession()).thenReturn(listOf(A to B))
        // The acceptor's hello travels to the initiator, who receives it
        whenever(b.sender.sendHello(any(), any())).doSuspendableAnswer {
            admitted(a.receive(b.sendOf(B, A, "06060606-0606-4606-8606-060606060606", RatchetWire.TYPE_HELLO, "{}")))
            true
        }
        val sweepA = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { a.sessions.flushUntilCancelled { } }
        val sweepB = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { b.sessions.flushUntilCancelled { } }
        runCurrent()
        verify(a.messages, never()).flushAwaitingSession(any(), any())

        b.service.acceptInit(B, A, NOW / 1000 + 1, bodyOf(envelope))
        runCurrent()

        verify(b.sender).sendHello(B, A)
        assertNull("the acceptor stopped owing it", b.service.owedOf(B, A))
        assertTrue(a.service.hasSession(A, B))
        verify(a.messages).flushAwaitingSession(A, B)
        sweepA.cancelAndJoin()
        sweepB.cancelAndJoin()
    }

    @Test
    fun `a session made while no collector ran is served by the sweep of the next connect, and the debt is cleared`() = runTest {
        val b = Device("b", setOf(B to A, B to C))
        val bundle = Device("a", setOf(A to B)).service.mintBundle(A)
        // The session is committed and the process dies before anything is flushed
        b.service.acceptInit(B, A, NOW / 1000 + 1, init("restored", bundle, haveUntil = 123))
        // A group copy for C waits and C's session exists (made before the kill, nudge lost)
        b.service.startOutbound(B, C, Device("c", setOf(C to B)).service.mintBundle(C))
        whenever(b.messages.pairsAwaitingSession()).thenReturn(listOf(B to C))
        whenever(b.sender.sendHello(any(), any())).thenReturn(true)

        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { b.sessions.flushUntilCancelled { } }
        runCurrent()

        verify(b.sender).sendHello(B, A)
        verify(b.messages).flushAwaitingSession(B, A)
        verify(b.messages).resendUndelivered(B, A, 123L)
        verify(b.control).owePeerTimer(B, A)
        verify(b.control).owePeerProfile(B, A)
        verify(b.messages).flushAwaitingSession(B, C)
        assertTrue(b.service.owedWork().isEmpty())
        job.cancelAndJoin()
    }

    @Test
    fun `a waiting pair with no session is asked for again at a connect of a linked device, under the DID it speaks as`() = runTest {
        // The outbox names our root, and the sessions live under the device DID
        val introductions: Introductions = mock()
        whenever(introductions.wireOf(ROOT)).thenReturn(B)
        whenever(introductions.resume(any(), any(), any())).doSuspendableAnswer {
            it.getArgument<suspend () -> Unit>(2).invoke()
        }
        val linked = Device("b", setOf(B to A, B to C), introductions = introductions)
        linked.service.startOutbound(B, A, Device("a", setOf(A to B)).service.mintBundle(A))
        whenever(linked.messages.pairsAwaitingSession()).thenReturn(listOf(ROOT to A, ROOT to C))

        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { linked.sessions.flushUntilCancelled { } }
        runCurrent()

        verify(linked.messages).flushAwaitingSession(B, A)
        verify(linked.sender).send(B, C, InitReason.NEW, null)
        verify(linked.sender, never()).send(eq(B), eq(A), any(), anyOrNull())
        job.cancelAndJoin()
    }

    @Test
    fun `a contact that never answers gets one init in the first day of hourly connects, and no more than one a week after`() = runTest {
        // Announced already, or announced at each new start of the app: the pace of the connects is the same
        val introductions: Introductions = mock()
        whenever(introductions.wireOf(ROOT)).thenReturn(B)
        whenever(introductions.resume(any(), any(), any())).doSuspendableAnswer { it.getArgument<suspend () -> Unit>(2).invoke() }
        // The chat as old as the link, or older
        for ((case, paired, most) in listOf(Triple("young", NOW, 2), Triple("old", NOW - 30 * DAY, 2))) {
            val linked = Device("b", setOf(ROOT to C), introductions = introductions)
            linked.pairedAt = paired
            whenever(linked.messages.pairsAwaitingSession()).thenReturn(listOf(ROOT to C))
            val inits = mutableListOf<Long>()
            whenever(linked.sender.send(any(), any(), any(), anyOrNull())).doSuspendableAnswer {
                if (linked.service.buildInit(B, C, InitReason.NEW) != null) inits += linked.clock - NOW
            }

            repeat(8 * 24) {
                val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { linked.sessions.flushUntilCancelled { } }
                runCurrent()
                job.cancelAndJoin()
                linked.clock += DAY / 24
            }

            assertEquals(case, listOf(0L), inits.filter { it < DAY })
            assertEquals("$case $inits", most, inits.size)
        }
    }

    @Test
    fun `a flush that failed leaves the resend owed, and the next connect sends it`() = runTest {
        val b = Device("b", setOf(B to A))
        val bundle = Device("a", setOf(A to B)).service.mintBundle(A)
        b.service.acceptInit(B, A, NOW / 1000 + 1, init("failed", bundle))
        whenever(b.sender.sendHello(any(), any())).thenReturn(true)
        var failing = true
        whenever(b.messages.resendUndelivered(any(), any(), anyOrNull())).doSuspendableAnswer {
            if (failing) throw IllegalStateException("boom")
        }

        val first = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { b.sessions.flushUntilCancelled { } }
        runCurrent()
        first.cancelAndJoin()
        assertTrue("the resend is still owed", b.service.owedOf(B, A)!!.resend)

        failing = false
        val second = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { b.sessions.flushUntilCancelled { } }
        runCurrent()

        assertNull(b.service.owedOf(B, A))
        second.cancelAndJoin()
    }

    @Test
    fun `an init asked for again within ten minutes is refused and costs no second resend, one after the ten minutes is answered`() = runTest {
        val b = Device("b", setOf(B to A))
        whenever(b.sender.sendHello(any(), any())).thenReturn(true)
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { b.sessions.flushUntilCancelled { } }
        runCurrent()

        val bundle = Device("a", setOf(A to B)).service.mintBundle(A)
        b.service.acceptInit(B, A, NOW / 1000 + 1, init("restored", bundle, haveUntil = 0))
        runCurrent()
        verify(b.messages, times(1)).resendUndelivered(B, A, 0L)
        assertNull(b.service.owedOf(B, A))

        repeat(5) { n ->
            b.clock += 1_000
            val again = b.service.acceptInit(B, A, NOW / 1000 + 2 + n, init("restored", Device("a$n", setOf(A to B)).service.mintBundle(A), haveUntil = 0))
            assertEquals(InitOutcome.REFUSED_RATE_LIMITED, again)
            runCurrent()
        }
        verify(b.sender, times(1)).sendHello(B, A)
        verify(b.messages, times(1)).resendUndelivered(B, A, 0L)

        b.clock += 10 * 60_000L
        assertEquals(InitOutcome.ACCEPTED, b.service.acceptInit(B, A, NOW / 1000 + 10, init("restored", bundle, haveUntil = 0)))
        runCurrent()
        verify(b.messages, times(2)).resendUndelivered(B, A, 0L)
        assertNull(b.service.owedOf(B, A))
        job.cancelAndJoin()
    }

    @Test
    fun `a resend stays owed while the account's link is down, and is sent when the link serves the account`() = runTest {
        val b = Device("b", setOf(B to A))
        val bundle = Device("a", setOf(A to B)).service.mintBundle(A)
        b.service.acceptInit(B, A, NOW / 1000 + 1, init("failed", bundle))
        whenever(b.sender.sendHello(any(), any())).thenReturn(true)
        whenever(b.sender.canSendFrom(B)).thenReturn(false)

        b.sessions.serveAccount(B)

        verify(b.messages, never()).resendUndelivered(any(), any(), anyOrNull())
        assertTrue("nothing went out, so the resend is still owed", b.service.owedOf(B, A)!!.resend)

        whenever(b.sender.canSendFrom(B)).thenReturn(true)
        b.sessions.serveAccount(B)

        verify(b.messages, times(1)).resendUndelivered(B, A, null)
        assertNull(b.service.owedOf(B, A))
    }

    @Test
    fun `a link that goes down during the resend leaves it owed`() = runTest {
        val b = Device("b", setOf(B to A))
        val bundle = Device("a", setOf(A to B)).service.mintBundle(A)
        b.service.acceptInit(B, A, NOW / 1000 + 1, init("failed", bundle))
        whenever(b.sender.sendHello(any(), any())).thenReturn(true)
        whenever(b.sender.canSendFrom(B)).thenReturn(true, false)

        b.sessions.serveAccount(B)

        verify(b.messages, times(1)).resendUndelivered(B, A, null)
        assertTrue("the link was down at the end, so some of it may not have left", b.service.owedOf(B, A)!!.resend)
    }

    @Test
    fun `a linked device asks its root for a session once the root's list names its DID, and once a day`() = runTest {
        // B is this device's DID of a chat, A our root; C is a DID no list names yet
        val device = Device("b", emptySet(), namedBy = mapOf(B to A))
        device.main = false
        doSuspendableAnswer {
            device.service.buildInit(B, A, InitReason.NEW)
            Unit
        }.whenever(device.sender).send(any(), any(), any(), anyOrNull())

        device.sessions.serveAccount(C)
        verify(device.sender, never()).send(any(), any(), any(), anyOrNull())

        device.sessions.serveAccount(B)
        device.clock += DAY - 1
        device.sessions.serveAccount(B)
        verify(device.sender, times(1)).send(B, A, InitReason.NEW, null)

        device.clock += 1
        device.sessions.serveAccount(B)
        verify(device.sender, times(2)).send(B, A, InitReason.NEW, null)
    }

    @Test
    fun `a removed device's sessions are forgotten under every DID of ours, and no other peer's`() = runTest {
        val device = "did:peer:removed-device"
        val main = Device("b", setOf(B to device, C to device, B to A))
        for ((our, peer) in listOf(B to device, C to device, B to A)) {
            val bundle = Device("p-$our-$peer", setOf(peer to our)).service.mintBundle(peer)
            main.service.acceptInit(our, peer, NOW / 1000 + 1, init("new", bundle))
        }
        assertTrue(main.service.hasSession(B, device) && main.service.hasSession(C, device) && main.service.hasSession(B, A))

        main.service.forgetDevice(device)

        assertEquals(listOf(false, false, true), listOf(main.service.hasSession(B, device), main.service.hasSession(C, device), main.service.hasSession(B, A)))
        assertEquals(listOf(null, null), listOf(main.database.ratchetDao().getPeer(B, device), main.database.ratchetDao().getPeer(C, device)))
        assertNotNull(main.database.ratchetDao().getPeer(B, A))
    }

    @Test
    fun `serving an account serves its pairs only`() = runTest {
        val b = Device("b", setOf(B to A, C to A))
        val toB = Device("a", setOf(A to B)).service.mintBundle(A)
        val toC = Device("a2", setOf(A to C)).service.mintBundle(A)
        b.service.acceptInit(B, A, NOW / 1000 + 1, init("failed", toB))
        b.service.acceptInit(C, A, NOW / 1000 + 1, init("failed", toC))
        whenever(b.sender.sendHello(any(), any())).thenReturn(true)

        b.sessions.serveAccount(B)

        verify(b.sender).sendHello(B, A)
        verify(b.sender, never()).sendHello(C, A)
        assertNull(b.service.owedOf(B, A))
        assertNotNull("the other account still owes", b.service.owedOf(C, A))
    }

    @Test
    fun `a connection serves no pair of a held mailbox, and the mailbox's link serves it`() = runTest {
        val b = Device("b", setOf(B to A, C to A), held = setOf(B))
        val toB = Device("a", setOf(A to B)).service.mintBundle(A)
        val toC = Device("a2", setOf(A to C)).service.mintBundle(A)
        b.service.acceptInit(B, A, NOW / 1000 + 1, init("new", toB))
        b.service.acceptInit(C, A, NOW / 1000 + 1, init("new", toC))
        whenever(b.sender.sendHello(any(), any())).thenReturn(true)

        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { b.sessions.flushUntilCancelled { } }
        runCurrent()

        verify(b.sender).sendHello(C, A)
        verify(b.sender, never()).sendHello(B, A)

        b.sessions.serveAccount(B)

        verify(b.sender).sendHello(B, A)
        job.cancelAndJoin()
    }

    @Test
    fun `a session that arrives on a held mailbox is served only while its link is up, and says which pair it was`() = runTest {
        val b = Device("b", setOf(B to A, B to C), held = setOf(B))
        val ready = mutableListOf<Pair<String, String>>()
        val reaches = mutableListOf<String?>()
        whenever(b.sender.sendHello(any(), any())).doSuspendableAnswer {
            reaches += MailboxReach.current()?.mailbox
            true
        }
        // The collector of the main connection runs too, and takes none of these
        val main = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { b.sessions.flushUntilCancelled { pair -> pair?.let { ready += it } } }
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { b.sessions.serveHeldSessions { ready += it } }
        runCurrent()

        b.service.acceptInit(B, A, NOW / 1000 + 1, init("new", Device("a2", setOf(A to B)).service.mintBundle(A)))
        runCurrent()
        verify(b.sender, never()).sendHello(B, A)

        b.up += B
        b.service.acceptInit(B, C, NOW / 1000 + 1, init("new", Device("c", setOf(C to B)).service.mintBundle(C)))
        runCurrent()

        verify(b.sender).sendHello(B, C)
        assertEquals(listOf(B to A, B to C), ready)
        assertEquals(listOf<String?>(B), reaches)

        // One made on a spare from the link pair writes nothing by itself, link up or not: its mailbox's own link-up does
        val d = "did:peer:2.EzD"
        RatchetSpareSessions { b.service }.start(B, d, Device("d", setOf(d to B)).service.mintBundle(d))
        runCurrent()

        assertEquals(listOf(B to A, B to C), ready)
        verify(b.messages, never()).flushAwaitingSession(B, d)
        job.cancelAndJoin()
        main.cancelAndJoin()
    }

    @Test
    fun `a connection announces no restore out of a held mailbox, and the mailbox's link does`() = runTest {
        val d = Device("d", setOf(B to "did:peer:2.EzD", C to "did:peer:2.EzE"), held = setOf(B))

        d.sessions.announceRestored()

        verify(d.sender).send(C, "did:peer:2.EzE", InitReason.RESTORED, HAVE_UNTIL)
        verify(d.sender, never()).send(eq(B), any(), any(), any())

        d.sessions.announceRestored(B)

        verify(d.sender).send(B, "did:peer:2.EzD", InitReason.RESTORED, HAVE_UNTIL)
        verify(d.sender, times(1)).send(eq(C), any(), any(), any())
    }

    @Test
    fun `a first frame the mediator did not take stays owed`() = runTest {
        val b = Device("b", setOf(B to A))
        val bundle = Device("a", setOf(A to B)).service.mintBundle(A)
        b.service.acceptInit(B, A, NOW / 1000 + 1, init("new", bundle))
        whenever(b.sender.sendHello(any(), any())).thenReturn(false)

        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { b.sessions.flushUntilCancelled { } }
        runCurrent()

        assertTrue(b.service.owedOf(B, A)!!.hello)
        job.cancelAndJoin()
    }

    // restore

    @Test
    fun `a restored device whose first undecryptable frame arrives before the announcement sends restored with have_until`() = runTest {
        val a = Device("a", setOf(A to B))
        val b = Device("b", setOf(B to A))
        pair(a, b)
        val queued = a.send(A, B, "07070707-0707-4707-8707-070707070707", "while you reinstalled")
        // B is a restored device: the conversations are back, no account, no session, no peer record
        val restored = Device("b-restored", setOf(B to A))

        assertEquals(DropReason.RESET_REQUESTED, dropped(restored.receive(queued)))

        verify(restored.sender).send(B, A, InitReason.RESTORED, HAVE_UNTIL)
        verify(restored.sender, never()).send(any(), any(), eq(InitReason.FAILED), any())
    }

    @Test
    fun `once an init was sent to a peer, its next undecryptable frame asks for a failed reset, rate-limited`() = runTest {
        val a = Device("a", setOf(A to B))
        val restored = Device("b-restored", setOf(B to A))
        pair(a, Device("b", setOf(B to A)))
        restored.service.buildInit(B, A, InitReason.RESTORED, HAVE_UNTIL)

        restored.receive(a.send(A, B, "08080808-0808-4808-8808-080808080808", "queued"))

        verify(restored.sender).send(B, A, InitReason.FAILED, null)
        verify(restored.sender, never()).send(any(), any(), eq(InitReason.RESTORED), any())
    }

    @Test
    fun `a failed init is sent once per ten minutes per peer, and a restored one is never held back`() = runTest {
        val a = Device("a", setOf(A to B))

        assertNotNull(a.service.buildInit(A, B, InitReason.FAILED))
        assertNull("a second failed within ten minutes", a.service.buildInit(A, B, InitReason.FAILED))
        assertNull("a new one is limited too", a.service.buildInit(A, B, InitReason.NEW))
        assertNotNull("restored is not limited", a.service.buildInit(A, B, InitReason.RESTORED, HAVE_UNTIL))
        a.clock += 10 * 60 * 1000L + 1
        assertNotNull("after ten minutes", a.service.buildInit(A, B, InitReason.FAILED))
    }

    @Test
    fun `the restore pass asks only the pairs with no session and no recent init, and names have_until`() = runTest {
        val a = Device("a", setOf(A to B))
        val d = Device("d", setOf(B to A, B to C, B to "did:peer:2.EzD", B to "did:peer:2.EzE"))
        pair(a, d)
        // B already has a session with A, was asked C seconds ago, and has nothing for D and E
        admitted(d.receive(a.send(A, B, "09090909-0909-4909-8909-090909090909", "hi")))
        d.service.buildInit(B, C, InitReason.NEW)

        d.sessions.announceRestored()

        verify(d.sender, never()).send(eq(B), eq(A), any(), any())
        verify(d.sender, never()).send(eq(B), eq(C), any(), any())
        verify(d.sender).send(B, "did:peer:2.EzD", InitReason.RESTORED, HAVE_UNTIL)
        verify(d.sender).send(B, "did:peer:2.EzE", InitReason.RESTORED, HAVE_UNTIL)
    }

    @Test
    fun `a linked device announces nothing as restored`() = runTest {
        val d = Device("d", setOf(B to C, B to "did:peer:2.EzD"))
        d.main = false

        d.sessions.announceRestored()

        verify(d.sender, never()).send(any(), any(), any(), any())
    }

    @Test
    fun `the restore pass asks a pair under a day old every ten minutes and an older one every seven days`() = runTest {
        val hour = 60 * 60 * 1000L
        val minute = 60 * 1000L
        // pair age, time since the last init, whether another goes out
        val cases = listOf(
            Triple(hour, 5 * minute, false),
            Triple(hour, 11 * minute, true),
            Triple(48 * hour, 11 * minute, false),
            Triple(48 * hour, 6 * 24 * hour, false),
            Triple(48 * hour, 7 * 24 * hour + minute, true),
        )
        for ((age, elapsed, repeats) in cases) {
            val d = Device("d", setOf(B to C))
            d.pairedAt = d.clock - age
            d.service.buildInit(B, C, InitReason.RESTORED, HAVE_UNTIL)
            d.clock += elapsed

            d.sessions.announceRestored()

            verify(d.sender, times(if (repeats) 1 else 0)).send(B, C, InitReason.RESTORED, HAVE_UNTIL)
        }
    }

    @Test
    fun `an init that never left is asked for again at the next connect`() = runTest {
        val d = Device("d", setOf(B to C))
        d.pairedAt = d.clock - 48 * 60 * 60 * 1000L
        d.service.buildInit(B, C, InitReason.RESTORED, HAVE_UNTIL)
        assertFalse(d.service.needsSession(B, C, AppConstants.Ratchet.RESTORE_OLD_PAIR_INTERVAL_MS))

        d.service.initNotSent(B, C)

        assertTrue(d.service.needsSession(B, C, AppConstants.Ratchet.RESTORE_OLD_PAIR_INTERVAL_MS))
    }

    @Test
    fun `an init that arrived inside the ratchet is not the frame the protocol defines`() = runTest {
        val b = Device("b", setOf(B to A))
        val bundle = Device("a", setOf(A to B)).service.mintBundle(A)
        fun document(channel: String) = JSONObject()
            .put("type", RatchetWire.TYPE_INIT)
            .put("from", A)
            .put("to", org.json.JSONArray().put(B))
            .put("channel", channel)
            .put("created_time", NOW / 1000 + 1)
            .put("body", init("new", bundle))
            .toString()

        b.sessions.handleInit(document("ratchet"))
        assertFalse(b.service.hasSession(B, A))

        b.sessions.handleInit(document("bare"))
        assertTrue(b.service.hasSession(B, A))
    }

    // failures with several sessions

    /** A second session of the pair on [device], newer in use than any it has, so it is tried first. */
    private suspend fun addSessionFirst(device: Device, our: String, peer: String) {
        val blob = device.crypto.startOutbound(device.crypto.newAccount(), ByteArray(32), ByteArray(32), FakeRatchetCrypto.kemFor(ByteArray(32)), FakeRatchetCrypto.capsFor(ByteArray(32)))
        device.database.ratchetDao().putSession(RatchetSessionEntity(device.crypto.sessionId(blob), our, peer, blob, NOW, lastRxAt = NOW * 2))
    }

    @Test
    fun `a duplicate is conclusive even when another session of the pair says it is not theirs`() = runTest {
        val a = Device("a", setOf(A to B))
        val b = Device("b", setOf(B to A))
        establish(a, b)
        val frame = a.send(A, B, "0a0a0a0a-0a0a-4a0a-8a0a-0a0a0a0a0a0a", "once")
        admitted(b.receive(frame))
        addSessionFirst(b, B, A)

        // The mediator redelivers it and the journal does not know this digest
        val outcome = b.receive(frame, digest = "a-new-digest")

        assertEquals(DropReason.DUPLICATE, dropped(outcome))
        verify(b.sender, never()).send(any(), any(), any(), any())
    }

    @Test
    fun `a frame no session of the pair opens asks for one reset, however many sessions there are`() = runTest {
        val a = Device("a", setOf(A to B))
        val b = Device("b", setOf(B to A))
        establish(a, b)
        addSessionFirst(b, B, A)
        val stranger = RatchetFrame(A, B, listOf(B), "MSG|not-a-session|0|x".toByteArray(), "stranger", NOW / 1000)

        assertEquals(DropReason.RESET_REQUESTED, dropped(b.receive(stranger)))

        verify(b.sender).send(B, A, InitReason.FAILED, null)
    }

    @Test
    fun `a frame too far ahead of its session asks for a reset`() = runTest {
        val a = Device("a", setOf(A to B))
        val b = Device("b", setOf(B to A))
        establish(a, b)
        val sid = b.database.ratchetDao().sessionsOf(B, A).first().sessionId
        val ahead = RatchetFrame(A, B, listOf(B), "MSG|$sid|5000|x".toByteArray(), "far-ahead", NOW / 1000)

        assertEquals(DropReason.RESET_REQUESTED, dropped(b.receive(ahead)))

        verify(b.sender).send(B, A, InitReason.FAILED, null)
    }

    // the session cap and the choice of session

    @Test
    fun `a pair holds at most four sessions, the least recently used one goes, and a send uses the one that last decrypted`() = runTest {
        val a = Device("a", setOf(A to B))
        val b = Device("b", setOf(B to A))
        pair(a, b)
        val dao = b.database.ratchetDao()
        // Four sessions already, the oldest the least recently used
        val old = (1..4).map { n ->
            val blob = b.crypto.startOutbound(b.crypto.newAccount(), ByteArray(32), ByteArray(32), FakeRatchetCrypto.kemFor(ByteArray(32)), FakeRatchetCrypto.capsFor(ByteArray(32)))
            RatchetSessionEntity(b.crypto.sessionId(blob), B, A, blob, createdAt = NOW - 1000L * (10 - n), lastRxAt = if (n == 1) 0 else NOW - 100L * (10 - n))
                .also { dao.putSession(it) }
        }

        // A pre-key message makes the fifth
        admitted(b.receive(a.send(A, B, "0b0b0b0b-0b0b-4b0b-8b0b-0b0b0b0b0b0b", "hello")))

        val kept = dao.sessionsOf(B, A)
        assertEquals(4, kept.size)
        assertFalse("the oldest, never used one was dropped", kept.any { it.sessionId == old[0].sessionId })
        // The new one decrypted just now, so it is the one a send uses
        val ct = String(b.service.encrypt(B, A, "x".toByteArray()))
        assertTrue(ct, ct.contains(kept.first().sessionId))
        assertEquals(kept.maxByOrNull { it.lastRxAt }!!.sessionId, kept.first().sessionId)
    }

    // removal

    @Test
    fun `a frame from a member removed from the group asks for no reset`() = runTest {
        val known = mutableSetOf(B to A)
        val a = Device("a", setOf(A to B))
        val b = Device("b", known)
        pair(a, b)
        admitted(b.receive(a.send(A, B, "0c0c0c0c-0c0c-4c0c-8c0c-0c0c0c0c0c0c", "member")))
        // The member is removed: the row goes, and with it the session and the pinned key
        known.clear()
        b.service.forgetPeer(B, A)
        assertFalse(b.service.hasSession(B, A))

        val outcome = b.receive(a.send(A, B, "0d0d0d0d-0d0d-4d0d-8d0d-0d0d0d0d0d0d", "still sending"))

        assertEquals(DropReason.RESET_REQUESTED, dropped(outcome))
        verify(b.sender, never()).send(any(), any(), any(), any())
        assertNull(b.database.ratchetDao().getPeer(B, A))
    }

    // a carrier that is not the mediator

    @Test
    fun `openLive opens a message on an existing session and stores that session`() = runTest {
        val a = Device("a", setOf(A to B))
        val b = Device("b", setOf(B to A))
        pair(a, b)
        admitted(b.receive(a.send(A, B, "0e0e0e0e-0e0e-4e0e-8e0e-0e0e0e0e0e0e", "hello")))
        val before = a.sessionBlob(A, B)
        val ct = b.service.encrypt(B, A, "key".toByteArray())

        val opened = a.service.openLive(A, B, ct)

        assertEquals("key", String(opened!!))
        assertFalse("the receive moved the session on", before.contentEquals(a.sessionBlob(A, B)))
    }

    @Test
    fun `openLive takes the pre-key message of a pair whose identity key is pinned and refuses it otherwise`() = runTest {
        val a = Device("a", setOf(A to B))
        val b = Device("b", setOf(B to A))
        pair(a, b)
        val prekey = a.service.encrypt(A, B, "key".toByteArray())

        assertNull("no pinned identity key for the pair", b.service.openLive(B, A, prekey))
        assertFalse(b.service.hasSession(B, A))

        assertTrue(b.service.startOutbound(B, A, a.service.mintBundle(A)))
        assertEquals("key", String(b.service.openLive(B, A, prekey)!!))
    }

    @Test
    fun `a session openLive makes for a caller that holds it is announced only when the caller says so`() = runTest {
        val a = Device("a", setOf(A to B))
        val b = Device("b", setOf(B to A))
        pair(a, b)
        val prekey = a.service.encrypt(A, B, "key".toByteArray())
        assertTrue(b.service.startOutbound(B, A, a.service.mintBundle(A)))
        val announced = mutableListOf<SessionReady>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { b.service.sessionReady.collect { announced += it } }
        val held = mutableListOf<SessionReady>()

        assertEquals("key", String(b.service.openLive(B, A, prekey, held = { held += it })!!))

        assertEquals(emptyList<SessionReady>(), announced)
        assertEquals(listOf(B to A), held.map { it.ourDid to it.peerDid })
        b.service.releaseHeld()
        assertEquals(listOf(Triple(B, A, true)), announced.map { Triple(it.ourDid, it.peerDid, it.wasHeld) })
    }

    @Test
    fun `openLive keeps nothing of a message its caller refuses, not even the session it would have made`() = runTest {
        val a = Device("a", setOf(A to B))
        val b = Device("b", setOf(B to A))
        val prekey = preKeyInRoom(a, b)
        val sessions = b.database.ratchetDao().sessionsOf(B, A).size
        var held = 0

        assertNull(b.service.openLive(B, A, prekey, accept = { false }, held = { held++ }))

        assertEquals(0, held)
        assertEquals(sessions, b.database.ratchetDao().sessionsOf(B, A).size)
        assertFalse(b.service.isHeld(B, A))
        assertEquals("nothing was spent: the same message still opens", "key", String(b.service.openLive(B, A, prekey, held = { held++ })!!))
        assertEquals(1, held)

        val next = a.service.encrypt(A, B, "again".toByteArray())
        assertNull(b.service.openLive(B, A, next, accept = { false }))
        assertEquals("on a session that was there too", "again", String(b.service.openLive(B, A, next)!!))
    }

    @Test
    fun `a reconnect in a call sends nothing to a pair made in its room, and what is owed leaves after the call and its wait`() = runTest {
        val a = Device("a", setOf(A to B))
        val b = Device("b", setOf(B to A))
        val prekey = preKeyInRoom(a, b)
        whenever(b.messages.pairsAwaitingSession()).thenReturn(listOf(B to A))
        assertNotNull(b.service.openLive(B, A, prekey, held = {}))

        val inCall = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { b.sessions.flushUntilCancelled { } }
        b.sessions.serveAccount(B)
        runCurrent()
        inCall.cancelAndJoin()
        b.clock += 3_600_000
        assertTrue("however long the call lasts", b.service.isHeld(B, A))
        verify(b.messages, never()).flushAwaitingSession(any(), any())

        val connected = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { b.sessions.flushUntilCancelled { } }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { b.service.releaseHeld() }
        // A call that begins before the wait is over holds the pair again
        advanceTimeBy(29_000)
        b.clock += 29_000
        b.service.keepHeld()
        advanceTimeBy(300_000)
        b.clock += 300_000
        runCurrent()
        verify(b.messages, never()).flushAwaitingSession(any(), any())

        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { b.service.releaseHeld() }
        advanceTimeBy(29_999)
        b.clock += 29_999
        runCurrent()
        verify(b.messages, never()).flushAwaitingSession(any(), any())
        advanceTimeBy(270_002)
        b.clock += 270_002
        runCurrent()

        verify(b.messages).flushAwaitingSession(B, A)
        assertFalse(b.service.isHeld(B, A))
        connected.cancelAndJoin()
    }

    @Test
    fun `a frame from the person releases a pair made in a call's room once the call is over, not while it is on`() = runTest {
        val a = Device("a", setOf(A to B))
        val b = Device("b", setOf(B to A))
        val prekey = preKeyInRoom(a, b)
        assertNotNull(b.service.openLive(B, A, prekey, held = {}))

        admitted(b.receive(a.send(A, B, "1a1a1a1a-1a1a-4a1a-8a1a-1a1a1a1a1a1a", "in the call")))
        assertTrue(b.service.isHeld(B, A))

        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { b.service.releaseHeld() }
        runCurrent()
        admitted(b.receive(a.send(A, B, "1b1b1b1b-1b1b-4b1b-8b1b-1b1b1b1b1b1b", "after it")))

        assertFalse(b.service.isHeld(B, A))
    }

    @Test
    fun `a session made in the room owes the seat our ring key again, in the same write`() = runTest {
        val a = Device("a", setOf(A to B))
        val b = Device("b", setOf(B to A))
        val prekey = preKeyInRoom(a, b)
        val ringKeys: GroupRingKeyDao = mock()

        assertNotNull(RatchetPairCipher(b.service, dagger.Lazy { ringKeys }).open(B, A, prekey) { true })

        verify(ringKeys).clearSent(A)
    }

    /** A pre-key message of [a] that [b], which has the key of [a] pinned, has not seen: what a first contact in a call's room is. */
    private suspend fun preKeyInRoom(a: Device, b: Device): ByteArray {
        pair(a, b)
        val prekey = a.service.encrypt(A, B, "key".toByteArray())
        assertTrue(b.service.startOutbound(B, A, a.service.mintBundle(A)))
        return prekey
    }

    @Test
    fun `openLive refuses garbage and a replay, changes no session and asks for no reset`() = runTest {
        val a = Device("a", setOf(A to B))
        val b = Device("b", setOf(B to A))
        pair(a, b)
        val prekey = a.service.encrypt(A, B, "first".toByteArray())
        admitted(b.receive(a.send(A, B, "0f0f0f0f-0f0f-4f0f-8f0f-0f0f0f0f0f0f", "hello")))
        val reply = b.service.encrypt(B, A, "key".toByteArray())
        assertNotNull(a.service.openLive(A, B, reply))
        val settled = a.sessionBlob(A, B)

        val outcomes = listOf("garbage".toByteArray(), reply).map { a.service.openLive(A, B, it) }

        assertEquals(listOf(null, null), outcomes)
        assertArrayEquals(settled, a.sessionBlob(A, B))
        verify(a.sender, never()).send(any(), any(), any(), any())
        // A peer with no session at all is no reason to make one
        assertNull(b.service.openLive(B, C, prekey))
        assertFalse(b.service.hasSession(B, C))
    }
}

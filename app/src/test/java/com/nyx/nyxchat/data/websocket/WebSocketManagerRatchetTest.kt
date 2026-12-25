package com.nyx.nyxchat.data.websocket

import androidx.room.Room
import androidx.room.withTransaction
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.dao.AccountDao
import com.nyx.nyxchat.data.local.database.entity.InboxState
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.ratchet.FakeRatchetCrypto
import com.nyx.nyxchat.data.ratchet.RatchetCrypto
import com.nyx.nyxchat.data.ratchet.RatchetCryptoProvider
import com.nyx.nyxchat.data.ratchet.RatchetInitSender
import com.nyx.nyxchat.data.ratchet.RatchetPeerDirectory
import com.nyx.nyxchat.data.ratchet.RatchetService
import com.nyx.nyxchat.data.ratchet.RatchetWire
import com.nyx.nyxchat.data.repository.MediatorDidRepositoryImpl
import com.nyx.nyxchat.data.websocket.control.ControlCorrelator
import com.nyx.nyxchat.domain.auth.NoEngagedCallHook
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.repository.MediatorDidRepository
import com.nyx.nyxchat.openKeyGate
import com.nyx.nyxchat.unpackedOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeast
import org.mockito.kotlin.mock
import org.mockito.kotlin.spy
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import uniffi.navia_core.UnpackedMessage
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor

/**
 * The inbound pipeline with the ratchet layer: a
 * frame of type `navia-ratchet/1.0/msg` is decrypted inside the journal's admission transaction, so
 * a kill before the commit leaves the session untouched, a kill after it leaves a row the replay
 * finishes without a second decrypt, and a peer frame that is neither in the ratchet nor one of the
 * bare types never reaches a handler.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class WebSocketManagerRatchetTest {

    private companion object {
        const val TYPE_CHAT = "https://example.org/protocols/basic/1.0/message"
        const val ME = "did:peer:2.EzOwnDid"
        const val PEER = "did:peer:2.EzPeerDid"
        const val STRANGER = "did:peer:2.EzStrangerDid"
        const val HANDLER_ID = "recorder"
        const val ID = "11111111-1111-4111-8111-111111111111"
    }

    private val okHttpClient: OkHttpClient = mock()
    private val userPreferences: UserPreferences = mock()
    private val naviaManager: NaviaManager = mock()
    private val mediatorDidRepository: MediatorDidRepository = spy(MediatorDidRepositoryImpl({ mock<AccountDao>() }, naviaManager))
    private val keyGate = openKeyGate()
    private val unpacked = ConcurrentHashMap<String, UnpackedMessage>()
    private val scopes = mutableListOf<CoroutineScope>()
    private val ownCrypto = FakeRatchetCrypto("me")
    private val sender: RatchetInitSender = mock()

    private lateinit var database: TestAppDatabase
    private lateinit var journal: HookedInboxJournalDao
    private lateinit var service: RatchetService

    @Before
    fun setUp() {
        val direct = Executor { it.run() }
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(direct)
            .setTransactionExecutor(direct)
            .build()
        journal = HookedInboxJournalDao(database.inboxJournalDao())
        val directory = object : RatchetPeerDirectory {
            override suspend fun isKnownPeer(ourDid: String, peerDid: String) = ourDid == ME && peerDid == PEER

            override suspend fun isOurGroupDid(did: String) = false

            override suspend fun allPeers() = listOf(RatchetPeerDirectory.RatchetPeer(ME, PEER, 0))

            override suspend fun haveUntil(): Long? = null
        }
        val provider = object : RatchetCryptoProvider {
            override fun get(): RatchetCrypto = ownCrypto

            override fun release() = Unit
        }
        val transaction = object : DatabaseTransactionRunner {
            override suspend fun <R> invoke(block: suspend () -> R): R = database.withTransaction { block() }
        }
        service = RatchetService(database.ratchetDao(), journal, transaction, provider, directory, dagger.Lazy { sender }, { 1_700_000_000_000L })
    }

    @After
    fun tearDown() {
        scopes.forEach { it.cancel() }
        database.close()
    }

    private suspend fun stubInbound() {
        whenever(naviaManager.isWhistleDidIfOpen(any())).thenReturn(false)
        whenever(naviaManager.isMailboxDidIfOpen(any())).thenReturn(false)
        whenever(naviaManager.unpackIfOpen(any())).thenAnswer { invocation ->
            unpacked[invocation.getArgument<String>(0)] ?: throw IllegalStateException("not a DIDComm frame")
        }
        whenever(mediatorDidRepository.getOwnMediatorDid()).thenReturn("did:peer:2.EzServerFacingDid")
        whenever(naviaManager.packDirectIfOpen(any(), any(), any())).thenReturn("packed-ack")
        whenever(naviaManager.getIfOpen(any(), any())).thenReturn("")
    }

    private fun TestScope.processScope(): CoroutineScope {
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob())
        scopes += scope
        return scope
    }

    private fun manager(scope: CoroutineScope) = WebSocketManager(
        okHttpClient = okHttpClient,
        userPreferences = userPreferences,
        naviaManager = naviaManager,
        mediatorDidRepository = mediatorDidRepository,
        inboxJournalDao = dagger.Lazy { journal },
        ackTracker = AckTracker(),
        controlCorrelator = ControlCorrelator(),
        lockDeadlineCheck = { false },
        engagedCallHook = NoEngagedCallHook(),
        keyGate = keyGate,
        isInForeground = { true },
        coroutineScope = scope,
        ratchet = dagger.Lazy { service },
    )

    private fun delivery(deliveryId: String, payload: String) = "{\"delivery_id\":\"$deliveryId\",\"json\":\"$payload\"}"

    private fun frame(payload: String, message: UnpackedMessage): String {
        unpacked[payload] = message
        return payload
    }

    private suspend fun ackedIds(): List<String> {
        val acks = argumentCaptor<String>()
        verify(naviaManager, atLeast(0)).packDirectIfOpen(acks.capture(), any(), any())
        return acks.allValues.map { JSONObject(it).getJSONObject("body").getJSONArray("ids").getString(0) }
    }

    /** The outer message of a pre-key message from [from]: a peer's device that holds our bundle. */
    private suspend fun preKeyFrom(
        peer: RatchetService,
        peerCrypto: FakeRatchetCrypto,
        id: String,
        from: String = PEER,
        inner: ByteArray = RatchetWire.innerBytes(id, TYPE_CHAT, "{}", 1_700_000_000_000L),
    ): UnpackedMessage {
        val ct = peer.encrypt(from, ME, inner)
        return unpackedOf(
            id = "outer-$id",
            msgType = RatchetWire.TYPE_MSG,
            body = RatchetWire.outerBody(ct),
            from = from,
            to = listOf(ME),
        )
    }

    private suspend fun peerService(did: String = PEER): Pair<RatchetService, FakeRatchetCrypto> {
        val direct = Executor { it.run() }
        val peerDb = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(direct)
            .setTransactionExecutor(direct)
            .build()
        val crypto = FakeRatchetCrypto("peer")
        val peer = RatchetService(
            peerDb.ratchetDao(),
            peerDb.inboxJournalDao(),
            object : DatabaseTransactionRunner {
                override suspend fun <R> invoke(block: suspend () -> R): R = peerDb.withTransaction { block() }
            },
            object : RatchetCryptoProvider {
                override fun get(): RatchetCrypto = crypto

                override fun release() = Unit
            },
            object : RatchetPeerDirectory {
                override suspend fun isKnownPeer(ourDid: String, peerDid: String) = true

                override suspend fun isOurGroupDid(did: String) = false

                override suspend fun allPeers() = emptyList<RatchetPeerDirectory.RatchetPeer>()

                override suspend fun haveUntil(): Long? = null
            },
            dagger.Lazy { mock<RatchetInitSender>() },
            { 1_700_000_000_000L },
        )
        peer.startOutbound(did, ME, service.mintBundle(ME))
        return peer to crypto
    }

    // bare frames

    @Test
    fun `a peer frame that is neither in the ratchet nor a bare type is ACKed and reaches no handler`() = runTest {
        stubInbound()
        val events = mutableListOf<String>()
        val payload = frame("p-1", unpackedOf(id = ID, msgType = TYPE_CHAT, from = PEER, to = listOf(ME)))
        val manager = manager(processScope())
        manager.addMessageHandler(HANDLER_ID) { json -> events += json }

        manager.onInboundFrame(delivery("delivery-1", payload))
        advanceUntilIdle()

        assertEquals(emptyList<String>(), events)
        assertEquals(0, journal.count())
        assertEquals(listOf("delivery-1"), ackedIds())
    }

    @Test
    fun `a bare init reaches the handlers marked bare, with the outer created time`() = runTest {
        stubInbound()
        val events = mutableListOf<JSONObject>()
        val payload = frame("p-1", unpackedOf(id = ID, msgType = RatchetWire.TYPE_INIT, body = "{}", from = PEER, to = listOf(ME)))
        val manager = manager(processScope())
        manager.addMessageHandler(HANDLER_ID) { json -> events += JSONObject(json) }

        manager.onInboundFrame(delivery("delivery-1", payload))
        advanceUntilIdle()

        assertEquals(1, events.size)
        assertEquals("bare", events.single().getString("channel"))
        assertEquals(1_700_000_000L, events.single().getLong("created_time"))
    }

    @Test
    fun `a bare INVITE is refused and reaches no handler`() = runTest {
        stubInbound()
        val events = mutableListOf<JSONObject>()
        val manager = manager(processScope())
        manager.addMessageHandler(HANDLER_ID) { json -> events += JSONObject(json) }
        val payload = frame("p-0", unpackedOf(id = "11111111-1111-4111-8111-111111111110", msgType = DidCommTypes.INVITE, body = "{}", from = PEER, to = listOf(ME)))

        manager.onInboundFrame(delivery("delivery-0", payload))
        advanceUntilIdle()

        assertTrue(events.isEmpty())
        assertEquals(listOf("delivery-0"), ackedIds().filter { it == "delivery-0" })
    }

    // ratchet frames

    @Test
    fun `a ratchet frame reaches the handlers as its inner message, marked ratchet`() = runTest {
        stubInbound()
        val (peer, crypto) = peerService()
        val events = mutableListOf<JSONObject>()
        val payload = frame("p-1", preKeyFrom(peer, crypto, ID))
        val manager = manager(processScope())
        manager.addMessageHandler(HANDLER_ID) { json -> events += JSONObject(json) }

        manager.onInboundFrame(delivery("delivery-1", payload))
        advanceUntilIdle()

        assertEquals(1, events.size)
        assertEquals(ID, events.single().getString("id"))
        assertEquals(TYPE_CHAT, events.single().getString("type"))
        assertEquals("ratchet", events.single().getString("channel"))
        assertEquals(PEER, events.single().getString("from"))
        assertEquals(InboxState.DONE.name, journal.getByMessage(PEER, ID)?.state)
        assertEquals(listOf("delivery-1"), ackedIds())
    }

    @Test
    fun `a kill before the journal commit leaves the session untouched, and the redelivery decrypts once`() = runTest {
        stubInbound()
        val (peer, crypto) = peerService()
        val events = mutableListOf<String>()
        val payload = frame("p-1", preKeyFrom(peer, crypto, ID))
        journal.beforeAdmit = { throw IllegalStateException("process killed") }
        val first = processScope()
        val before = manager(first)
        before.addMessageHandler(HANDLER_ID) { json -> events += json }
        before.onInboundFrame(delivery("delivery-1", payload))
        advanceUntilIdle()
        first.cancel()

        // The session and the one-time key were not spent: the decrypt rolled back with the row
        assertEquals(0, journal.count())
        assertNull(database.ratchetDao().sessionsOf(ME, PEER).firstOrNull())
        assertEquals(emptyList<String>(), ackedIds())

        journal.beforeAdmit = {}
        val after = manager(processScope())
        after.addMessageHandler(HANDLER_ID) { json -> events += json }
        after.onInboundFrame(delivery("delivery-2", payload))
        advanceUntilIdle()

        assertEquals(1, events.size)
        assertNotNull(database.ratchetDao().sessionsOf(ME, PEER).firstOrNull())
        assertEquals(listOf("delivery-2"), ackedIds())
    }

    @Test
    fun `a frame that cannot be admitted is ACKed with nothing stored, and the next one is handled`() = runTest {
        stubInbound()
        val (peer, crypto) = peerService()
        val events = mutableListOf<String>()
        val manager = manager(processScope())
        manager.addMessageHandler(HANDLER_ID) { json -> events += JSONObject(json).getString("id") }
        journal.beforeAdmit = { throw StackOverflowError() }

        manager.onInboundFrame(delivery("delivery-1", frame("p-1", preKeyFrom(peer, crypto, ID))))
        advanceUntilIdle()

        assertEquals(0, journal.count())
        assertNull(database.ratchetDao().sessionsOf(ME, PEER).firstOrNull())
        assertEquals(listOf("delivery-1"), ackedIds())

        journal.beforeAdmit = {}
        val next = "11111111-1111-4111-8111-111111111112"
        manager.onInboundFrame(delivery("delivery-2", frame("p-2", preKeyFrom(peer, crypto, next))))
        advanceUntilIdle()

        assertEquals(listOf(next), events)
    }

    @Test
    fun `an unreadable inner message is dropped and ACKed for good, and the next one is handled`() = dropsForGood("[".repeat(100_000))

    @Test
    fun `an inner message over the parsing limits is dropped and ACKed for good, and the next one is handled`() = dropsForGood("""{"id":"$ID","type":"t","body":"b","x":[""" + "{},".repeat(4 * 1024 * 1024 / 3) + "0]}")

    private fun dropsForGood(inner: String) = runTest {
        stubInbound()
        val (peer, crypto) = peerService(STRANGER)
        val events = mutableListOf<String>()
        val first = processScope()
        val before = manager(first)
        before.addMessageHandler(HANDLER_ID) { json -> events += JSONObject(json).getString("id") }

        before.onInboundFrame(delivery("delivery-1", frame("p-1", preKeyFrom(peer, crypto, ID, STRANGER, inner.toByteArray()))))
        advanceUntilIdle()

        assertEquals(listOf("delivery-1"), ackedIds())
        assertEquals(0, journal.count())
        assertNull(database.ratchetDao().sessionsOf(ME, STRANGER).firstOrNull())
        first.cancel()

        val after = manager(processScope())
        after.addMessageHandler(HANDLER_ID) { json -> events += JSONObject(json).getString("id") }
        after.replayInbox()
        after.onInboundFrame(delivery("delivery-2", frame("p-2", preKeyFrom(peer, crypto, ID, STRANGER))))
        advanceUntilIdle()

        assertEquals(listOf(ID), events)
        assertEquals(listOf("delivery-1", "delivery-2"), ackedIds())
    }

    @Test
    fun `a kill after the commit is replayed from the row, and the redelivery is not decrypted again`() = runTest {
        stubInbound()
        val (peer, crypto) = peerService()
        val events = mutableListOf<String>()
        val payload = frame("p-1", preKeyFrom(peer, crypto, ID))
        val first = processScope()
        val before = manager(first)
        before.addMessageHandler(HANDLER_ID) { kotlinx.coroutines.awaitCancellation() }
        before.onInboundFrame(delivery("delivery-1", payload))
        runCurrent()
        first.cancel()
        advanceUntilIdle()
        assertEquals(InboxState.PENDING.name, journal.getByMessage(PEER, ID)?.state)
        val decrypts = ownCrypto.decryptCalls.get()

        val after = manager(processScope())
        after.addMessageHandler(HANDLER_ID) { json -> events += JSONObject(json).getString("id") }
        after.replayInbox()
        after.onInboundFrame(delivery("delivery-2", payload))
        advanceUntilIdle()

        assertEquals(listOf(ID), events)
        assertEquals(decrypts, ownCrypto.decryptCalls.get())
        assertEquals(InboxState.DONE.name, journal.getByMessage(PEER, ID)?.state)
        assertEquals(listOf("delivery-2"), ackedIds())
    }
}

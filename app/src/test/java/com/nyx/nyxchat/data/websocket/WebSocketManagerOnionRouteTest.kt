package com.nyx.nyxchat.data.websocket

import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import com.nyx.nyxchat.data.local.database.dao.AccountDao
import com.nyx.nyxchat.data.local.database.dao.InboxAdmission
import com.nyx.nyxchat.data.local.database.dao.InboxJournalDao
import com.nyx.nyxchat.data.local.database.entity.InboxJournalEntity
import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.repository.MediatorDidRepositoryImpl
import com.nyx.nyxchat.data.tor.FakeKeyValueStore
import com.nyx.nyxchat.data.tor.MediatorRoute
import com.nyx.nyxchat.data.tor.MediatorRouteStore
import com.nyx.nyxchat.data.tor.PowSolver
import com.nyx.nyxchat.data.tor.routeStore
import com.nyx.nyxchat.data.websocket.control.ControlCorrelator
import com.nyx.nyxchat.domain.auth.EngagedCallHook
import com.nyx.nyxchat.domain.auth.LockDeadlineCheck
import com.nyx.nyxchat.domain.repository.MediatorDidRepository
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.unpackedOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.spy
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The main socket's two routes ("Use Tor for all chats", `docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle"): what the
 * manager asks of its dialer, what an onion AUTH carries (`account`, the proof of work) and a clearnet
 * one does not, the one immediate redial a `pow_required` earns, the migration a change of route is
 * (the old socket is gone before the new dial starts), and that nothing falls back to the clearnet
 * while Tor is not ready. The dialer is scripted; `BASE_URL_WEBSOCKET` comes from a gitignored
 * `.env`, so these are skipped, not failed, on a machine with none.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class WebSocketManagerOnionRouteTest {

    private companion object {
        const val SOCKET_DID = "did:peer:2.EzMediatorFacingDid"
        const val CHALLENGE = "Y2hhbGxlbmdlLTE"
        const val NEXT_CHALLENGE = "Y2hhbGxlbmdlLTI"
        const val BITS_KNOWN = 12
        const val BITS_NEW = 18
        const val COUNTER = 4_242L
        const val ACK_FRAME = "auth-ack-frame"
    }

    private val okHttpClient: OkHttpClient = mock()
    private val userPreferences: UserPreferences = mock()
    private val naviaManager: NaviaManager = mock()
    private val mediatorDidRepository: MediatorDidRepository = spy(MediatorDidRepositoryImpl({ mock<AccountDao>() }, naviaManager))
    private val inboxJournalDao: InboxJournalDao = mock()
    private val correlator = ControlCorrelator()
    private val preferences = FakeKeyValueStore()
    private var store: MediatorRouteStore = routeStore(preferences = preferences)

    /** What happened, in order: a dial made ready, a socket opened, a socket cancelled or closed. */
    private val events = mutableListOf<String>()

    /** The attempt numbers the dialer was asked for. */
    private val attempts = mutableListOf<Int>()
    private val listeners = mutableListOf<WebSocketListener>()
    private val sockets = mutableListOf<WebSocket>()
    private var torReady = true

    /** When set, [prepare] waits for it before it answers, even if its caller is cancelled. */
    private var prepareGate: CompletableDeferred<Unit>? = null
    private var sessionsEnded = 0
    private var authenticated = 0

    /** The app lock's deadline has passed: the session is closing. */
    private var sessionClosing = false

    private class RecordingSolver : PowSolver {
        val calls = mutableListOf<Triple<Int, String, Int>>()
        var failure: Exception? = null

        override suspend fun solve(nonce: ByteArray, did: String, bits: Int): Long {
            calls += Triple(nonce.size, did, bits)
            failure?.let { throw it }
            return COUNTER
        }
    }

    private val solver = RecordingSolver()

    private val dialer = object : MediatorSocketDialer {
        override suspend fun prepare(attempt: Int): MediatorDial? {
            attempts += attempt
            val route = store.route
            events += "prepare:${route.name.lowercase()}"
            prepareGate?.let { gate -> withContext(NonCancellable) { gate.await() } }
            if (route == MediatorRoute.ONION && !torReady) throw RouteNotReadyException()
            return object : MediatorDial {
                override val route = route

                override fun open(listener: WebSocketListener): WebSocket {
                    events += "open:${route.name.lowercase()}"
                    listeners += listener
                    val socket = mock<WebSocket>()
                    whenever(socket.send(any<String>())).thenReturn(true)
                    doAnswer { events += "cancel:${sockets.indexOf(socket)}" }.whenever(socket).cancel()
                    doAnswer {
                        events += "close:${sockets.indexOf(socket)}"
                        true
                    }.whenever(socket).close(any(), any())
                    sockets += socket
                    return socket
                }
            }
        }

        override fun onAuthenticated() {
            authenticated++
        }

        override fun endSession() {
            sessionsEnded++
        }
    }

    @Before
    fun setUp() {
        assumeTrue("Requires BASE_URL_WEBSOCKET from .env", BuildConfig.BASE_URL_WEBSOCKET.isNotBlank())
    }

    private suspend fun stubNavia() {
        whenever(naviaManager.generateDid(any(), any())).thenReturn(SOCKET_DID)
        whenever(naviaManager.isWhistleDidIfOpen(any())).thenReturn(false)
        whenever(naviaManager.isMailboxDidIfOpen(any())).thenReturn(false)
        whenever(naviaManager.packDirect(any(), any(), any())).thenReturn("packed-auth")
        whenever(mediatorDidRepository.getOwnMediatorDid()).thenReturn(SOCKET_DID)
        whenever(inboxJournalDao.admit(any())).thenAnswer { invocation ->
            InboxAdmission(invocation.getArgument<InboxJournalEntity>(0), isNew = true)
        }
        whenever(inboxJournalDao.pruneSettledBefore(any())).thenReturn(0)
    }

    private fun TestScope.manager(): WebSocketManager = WebSocketManager(
        okHttpClient = okHttpClient,
        userPreferences = userPreferences,
        naviaManager = naviaManager,
        mediatorDidRepository = mediatorDidRepository,
        inboxJournalDao = dagger.Lazy { inboxJournalDao },
        ackTracker = AckTracker(),
        controlCorrelator = correlator,
        lockDeadlineCheck = LockDeadlineCheck { sessionClosing },
        engagedCallHook = object : EngagedCallHook {
            override val isCallEngaged: StateFlow<Boolean> = MutableStateFlow(false)
        },
        keyGate = com.nyx.nyxchat.openKeyGate(),
        isInForeground = { true },
        coroutineScope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob(backgroundScope.coroutineContext[Job])),
        mediatorOrigin = MediatorOriginConfig("https://mediator.test"),
        reconnectRandom = { 0.5 },
        dialer = dialer,
        routeStore = store,
        powSolver = solver,
    )

    private fun onionHello(challenge: String = CHALLENGE, alg: String = "sha256", known: Int = BITS_KNOWN, new: Int = BITS_NEW) = "{\"type\":\"https://didcomm.org/navia/1.0/hello\",\"challenge\":\"$challenge\"," +
        "\"pow\":{\"alg\":\"$alg\",\"bits_known\":$known,\"bits_new\":$new}}"

    private fun clearnetHello(challenge: String = CHALLENGE) = "{\"type\":\"https://didcomm.org/navia/1.0/hello\",\"challenge\":\"$challenge\"}"

    private fun TestScope.openWith(index: Int, hello: String) {
        listeners[index].onOpen(sockets[index], mock<Response>())
        runCurrent()
        listeners[index].onMessage(sockets[index], hello)
        runCurrent()
    }

    private suspend fun TestScope.ack(index: Int) {
        val authMessages = argumentCaptor<String>()
        verify(naviaManager, atLeastOnce()).packDirect(authMessages.capture(), any(), any())
        val authId = JSONObject(authMessages.lastValue).getString("id")
        whenever(naviaManager.unpackIfOpen(ACK_FRAME)).thenReturn(
            unpackedOf(
                id = "auth-ack-id",
                msgType = "https://didcomm.org/navia/1.0/ack",
                body = "{\"ids\":[\"$authId\"]}",
                from = BuildConfig.FIXED_MEDIATOR_DID,
                to = listOf(SOCKET_DID),
            ),
        )
        listeners[index].onMessage(sockets[index], ACK_FRAME)
        runCurrent()
    }

    /** The AUTH body of the latest dial, as it was handed to Navia. */
    private suspend fun authBody(): JSONObject {
        val authMessages = argumentCaptor<String>()
        verify(naviaManager, atLeastOnce()).packDirect(authMessages.capture(), any(), any())
        return JSONObject(authMessages.lastValue).getJSONObject("body")
    }

    // the AUTH of each route

    @Test
    fun `an onion AUTH names the main account and carries the proof of work, at the new bits for an account not yet accepted there`() = runTest {
        stubNavia()
        store = routeStore(torForAll = true)
        val manager = manager()

        manager.connect()
        runCurrent()
        openWith(0, onionHello())

        val body = authBody()
        assertEquals("main", body.getString("account"))
        assertEquals(COUNTER, body.getJSONObject("pow").getLong("n"))
        assertEquals(setOf("n"), body.getJSONObject("pow").keys().asSequence().toSet())
        assertEquals(CHALLENGE, body.getString("challenge"))
        assertEquals(
            "the nonce is the challenge decoded, the DID is the AUTH's, the bits are the new account's",
            listOf(Triple(java.util.Base64.getUrlDecoder().decode(CHALLENGE).size, SOCKET_DID, BITS_NEW)),
            solver.calls,
        )
        assertEquals("the socket was opened on the onion route", listOf("open:onion"), events.filter { it.startsWith("open:") })
        verify(okHttpClient, never()).newWebSocket(any<Request>(), any())
    }

    @Test
    fun `with no privacy level chosen connect dials nothing, and it dials once the level is chosen`() = runTest {
        stubNavia()
        store = MediatorRouteStore(FakeKeyValueStore())
        val manager = manager()

        manager.connect()
        runCurrent()

        assertEquals(emptyList<String>(), events)

        store.chooseInitialLevel(PrivacyLevel.STANDARD)
        manager.connect()
        runCurrent()

        assertEquals(listOf("prepare:clearnet", "open:clearnet"), events)
    }

    @Test
    fun `a clearnet AUTH carries neither the account nor a proof, and asks the solver for nothing`() = runTest {
        stubNavia()
        val manager = manager()

        manager.connect()
        runCurrent()
        openWith(0, clearnetHello())

        val body = authBody()
        assertFalse(body.has("account"))
        assertFalse(body.has("pow"))
        assertEquals(emptyList<Triple<Int, String, Int>>(), solver.calls)
        assertEquals(listOf("prepare:clearnet", "open:clearnet"), events)
    }

    @Test
    fun `a clearnet hello that offers a proof is not answered with one`() = runTest {
        stubNavia()
        val manager = manager()

        manager.connect()
        runCurrent()
        openWith(0, onionHello())

        assertFalse(authBody().has("pow"))
        assertEquals(emptyList<Triple<Int, String, Int>>(), solver.calls)
    }

    @Test
    fun `an AUTH acknowledged over onion marks the account accepted, and the next onion AUTH offers the known bits`() = runTest {
        stubNavia()
        store = routeStore(torForAll = true, preferences = preferences)
        val manager = manager()
        manager.connect()
        runCurrent()
        openWith(0, onionHello())
        assertFalse(store.onionEstablished)

        ack(0)

        assertTrue(manager.isConnected.value)
        assertTrue(store.onionEstablished)
        assertEquals("the onion route hears that its socket authenticated", 1, authenticated)
        manager.onRouteChanged()
        runCurrent()
        openWith(1, onionHello(NEXT_CHALLENGE))
        assertEquals(listOf(BITS_NEW, BITS_KNOWN), solver.calls.map { it.third })
    }

    @Test
    fun `an AUTH acknowledged over the clearnet does not mark the onion route accepted`() = runTest {
        stubNavia()
        val manager = manager()
        manager.connect()
        runCurrent()
        openWith(0, clearnetHello())

        ack(0)

        assertTrue(manager.isConnected.value)
        assertFalse(store.onionEstablished)
    }

    @Test
    fun `a hello that offers another algorithm, or more bits than this client gives, is not answered and the connection is dropped`() = runTest {
        stubNavia()
        store = routeStore(torForAll = true)
        val manager = manager()
        manager.connect()
        runCurrent()

        openWith(0, onionHello(alg = "scrypt"))

        verify(naviaManager, never()).packDirect(any(), any(), any())
        assertEquals(emptyList<Triple<Int, String, Int>>(), solver.calls)
        assertFalse(manager.isConnected.value)
    }

    @Test
    fun `a hello that asks for more bits than the cap is not answered either`() = runTest {
        stubNavia()
        store = routeStore(torForAll = true)
        val manager = manager()
        manager.connect()
        runCurrent()

        openWith(0, onionHello(new = AppConstants.Whistle.POW_MAX_BITS + 1))

        verify(naviaManager, never()).packDirect(any(), any(), any())
        assertEquals(emptyList<Triple<Int, String, Int>>(), solver.calls)
    }

    @Test
    fun `an onion hello with no offer at all is not answered`() = runTest {
        stubNavia()
        store = routeStore(torForAll = true)
        val manager = manager()
        manager.connect()
        runCurrent()

        openWith(0, clearnetHello())

        verify(naviaManager, never()).packDirect(any(), any(), any())
    }

    @Test
    fun `a solver that fails ends the attempt, never sends an AUTH without a proof`() = runTest {
        stubNavia()
        store = routeStore(torForAll = true)
        solver.failure = IllegalStateException("pow_cancelled")
        val manager = manager()
        manager.connect()
        runCurrent()

        openWith(0, onionHello())

        verify(naviaManager, never()).packDirect(any(), any(), any())
        assertFalse(manager.isConnected.value)
    }

    // pow_required

    @Test
    fun `pow_required clears the accepted mark and redials once at once, at the new bits`() = runTest {
        stubNavia()
        store = routeStore(torForAll = true, preferences = preferences)
        store.setOnionEstablished(true)
        val manager = manager()
        manager.connect()
        runCurrent()
        openWith(0, onionHello())
        assertEquals("the known bits were offered first", listOf(BITS_KNOWN), solver.calls.map { it.third })

        listeners[0].onMessage(sockets[0], "pow_required")
        runCurrent()

        assertFalse(store.onionEstablished)
        assertEquals(
            "the dial was made again with no backoff",
            listOf("prepare:onion", "open:onion", "cancel:0", "prepare:onion", "open:onion"),
            events.filterNot { it.startsWith("close:") },
        )
        openWith(1, onionHello(NEXT_CHALLENGE))
        assertEquals(listOf(BITS_KNOWN, BITS_NEW), solver.calls.map { it.third })
    }

    @Test
    fun `a second pow_required before any AUTH is acknowledged goes through the backoff`() = runTest {
        stubNavia()
        store = routeStore(torForAll = true)
        val manager = manager()
        manager.connect()
        runCurrent()
        openWith(0, onionHello())
        listeners[0].onMessage(sockets[0], "pow_required")
        runCurrent()
        openWith(1, onionHello(NEXT_CHALLENGE))
        val dialsBefore = events.count { it == "prepare:onion" }

        listeners[1].onMessage(sockets[1], "pow_required")
        runCurrent()

        assertEquals("no second immediate redial", dialsBefore, events.count { it == "prepare:onion" })
        advanceTimeBy(1_001L)
        runCurrent()
        assertEquals("the backoff dials again", dialsBefore + 1, events.count { it == "prepare:onion" })
    }

    @Test
    fun `the first failed dial of an answered ring is followed at once over onion, by the next host, and every other one after the backoff`() {
        for ((onion, ring, atOnce) in listOf(Triple(true, true, true), Triple(true, false, false), Triple(false, true, false))) {
            runTest {
                stubNavia()
                store = routeStore(torForAll = onion)
                attempts.clear()
                listeners.clear()
                sockets.clear()
                val manager = manager()
                if (ring) manager.connectForRing() else manager.connect()
                runCurrent()

                listeners[0].onFailure(sockets[0], java.io.IOException(), null)
                runCurrent()
                assertEquals("onion=$onion ring=$ring", if (atOnce) listOf(0, 1) else listOf(0), attempts)

                advanceTimeBy(1_001L)
                assertEquals(listOf(0, 1), attempts)
                listeners[1].onFailure(sockets[1], java.io.IOException(), null)
                advanceTimeBy(1_900L)
                assertEquals("the second one waits", listOf(0, 1), attempts)
                manager.disconnect()
            }
        }
    }

    @Test
    fun `pow_required after the AUTH was acknowledged is no frame of the handshake and is left to the inbound pipeline`() = runTest {
        stubNavia()
        store = routeStore(torForAll = true)
        val manager = manager()
        manager.connect()
        runCurrent()
        openWith(0, onionHello())
        ack(0)

        listeners[0].onMessage(sockets[0], "pow_required")
        runCurrent()

        assertTrue("an authenticated connection is not redialled by a stray word", manager.isConnected.value)
        assertEquals(1, events.count { it == "prepare:onion" })
    }

    @Test
    fun `pow_required on the clearnet socket means nothing to the handshake`() = runTest {
        stubNavia()
        val manager = manager()
        manager.connect()
        runCurrent()
        openWith(0, clearnetHello())

        listeners[0].onMessage(sockets[0], "pow_required")
        runCurrent()

        assertEquals(listOf("prepare:clearnet", "open:clearnet"), events)
    }

    // Tor not ready: block and wait

    @Test
    fun `with Tor not ready there is no socket, the attempts go on, and the clearnet is never dialled`() = runTest {
        stubNavia()
        store = routeStore(torForAll = true)
        torReady = false
        val manager = manager()

        manager.connect()
        advanceTimeBy(10 * 60 * 1_000L)
        runCurrent()

        assertTrue("the dial was tried again and again: ${attempts.size}", attempts.size > 5)
        assertEquals("every attempt was an onion one", setOf("prepare:onion"), events.toSet())
        assertEquals(emptyList<WebSocket>(), sockets)
        assertFalse(manager.isConnected.value)
        verify(okHttpClient, never()).newWebSocket(any<Request>(), any())
        verify(naviaManager, never()).packDirect(any(), any(), any())
    }

    @Test
    fun `the attempt number grows with each failed try, so the next onion host is used`() = runTest {
        stubNavia()
        store = routeStore(torForAll = true)
        val manager = manager()

        manager.connect()
        runCurrent()
        listeners[0].onFailure(sockets[0], java.io.IOException(), null)
        advanceTimeBy(1_001)
        listeners[1].onFailure(sockets[1], java.io.IOException(), null)
        advanceTimeBy(2_001)

        assertEquals(listOf(0, 1, 2), attempts)
    }

    @Test
    fun `a lock deadline that passes while the dial is made ready uses no key and opens no socket`() = runTest {
        stubNavia()
        store = routeStore(torForAll = true)
        val gate = CompletableDeferred<Unit>()
        prepareGate = gate
        val manager = manager()
        manager.connect()
        runCurrent()

        sessionClosing = true
        gate.complete(Unit)
        runCurrent()

        verify(mediatorDidRepository, never()).getOrCreateOwnMediatorDid()
        assertTrue("no socket was opened", sockets.isEmpty())
    }

    @Test
    fun `while Tor is not ready the dial is asked every second, and the backoff does not move on`() = runTest {
        stubNavia()
        store = routeStore(torForAll = true)
        torReady = false
        val manager = manager()
        manager.connect()

        advanceTimeBy(5 * 60_000L)
        runCurrent()

        assertEquals("one ask a second", 301, attempts.size)
        assertEquals("no try was counted", setOf(0), attempts.toSet())

        torReady = true
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals("Tor ready: dialled within a second", 1, sockets.size)
        listeners[0].onFailure(sockets[0], java.io.IOException(), null)
        advanceTimeBy(1_001)
        assertEquals("the first failed dial waits the first delay", 2, sockets.size)
    }

    @Test
    fun `Tor that becomes ready is dialled on the next attempt, with nothing lost`() = runTest {
        stubNavia()
        store = routeStore(torForAll = true)
        torReady = false
        val manager = manager()
        manager.connect()
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(emptyList<WebSocket>(), sockets)

        torReady = true
        advanceTimeBy(60_000)
        runCurrent()

        assertEquals(1, sockets.size)
        assertTrue(events.contains("open:onion"))
    }

    @Test
    fun `a setting that cannot be read dials the onion route, never the clearnet`() = runTest {
        stubNavia()
        store = MediatorRouteStore(FakeKeyValueStore().also { it.readFails = true })
        val manager = manager()

        manager.connect()
        runCurrent()

        assertEquals(listOf("prepare:onion", "open:onion"), events)
        verify(okHttpClient, never()).newWebSocket(any<Request>(), any())
    }

    // the change of route

    @Test
    fun `turning Tor on closes the clearnet socket before any onion dial starts`() = runTest {
        stubNavia()
        val manager = manager()
        manager.connect()
        runCurrent()
        openWith(0, clearnetHello())
        ack(0)
        assertTrue(manager.isConnected.value)
        events.clear()

        store.setLevel(PrivacyLevel.TOR)
        manager.onRouteChanged()
        runCurrent()

        assertEquals(
            "the clearnet socket is cancelled first, then the onion dial is made ready and opened",
            listOf("cancel:0", "prepare:onion", "open:onion"),
            events,
        )
        assertFalse("the old connection no longer counts", manager.isConnected.value)
    }

    @Test
    fun `turning Tor off closes the onion socket and dials the clearnet`() = runTest {
        stubNavia()
        store = routeStore(torForAll = true)
        val manager = manager()
        manager.connect()
        runCurrent()
        openWith(0, onionHello())
        ack(0)
        events.clear()

        store.setLevel(PrivacyLevel.STANDARD)
        manager.onRouteChanged()
        runCurrent()

        assertEquals(listOf("cancel:0", "prepare:clearnet", "open:clearnet"), events)
    }

    @Test
    fun `a change of route resets the backoff, so the new route is dialled at once`() = runTest {
        stubNavia()
        store = routeStore(torForAll = true)
        torReady = false
        val manager = manager()
        manager.connect()
        advanceTimeBy(30_000)
        runCurrent()
        val tried = attempts.size

        store.setLevel(PrivacyLevel.STANDARD)
        manager.onRouteChanged()
        runCurrent()

        assertEquals("the clearnet was dialled without waiting for the backoff", "open:clearnet", events.last())
        assertEquals(tried + 1, attempts.size)
        assertEquals("the attempt count started over", 0, attempts.last())
    }

    @Test
    fun `a dial made ready for the old route is abandoned when the route changed before it opened`() = runTest {
        stubNavia()
        val manager = manager()
        val gate = CompletableDeferred<Unit>()
        prepareGate = gate
        manager.connect()
        runCurrent()
        assertEquals(listOf("prepare:clearnet"), events)

        // The choice is stored while the clearnet dial is still being made ready
        store.setLevel(PrivacyLevel.TOR)
        gate.complete(Unit)
        prepareGate = null
        runCurrent()

        assertFalse("no clearnet socket was opened after the choice was stored", events.contains("open:clearnet"))
        assertEquals(emptyList<WebSocket>(), sockets)
        manager.onRouteChanged()
        runCurrent()
        assertEquals("open:onion", events.last())
        verify(okHttpClient, never()).newWebSocket(any<Request>(), any())
    }

    @Test
    fun `a change of route with no connection wanted dials nothing`() = runTest {
        stubNavia()
        val manager = manager()
        manager.connect()
        runCurrent()
        manager.disconnect()
        events.clear()

        store.setLevel(PrivacyLevel.TOR)
        manager.onRouteChanged()
        runCurrent()

        assertEquals(emptyList<String>(), events)
    }

    // the end of a session

    @Test
    fun `a disconnect ends the dialer's session once, and dials nothing after it`() = runTest {
        stubNavia()
        store = routeStore(torForAll = true)
        val manager = manager()
        manager.connect()
        runCurrent()
        openWith(0, onionHello())
        ack(0)

        manager.disconnect()
        advanceUntilIdle()

        assertEquals(1, sessionsEnded)
        assertEquals(1, events.count { it == "open:onion" })
        assertEquals(1, events.count { it.startsWith("prepare:") })
    }
}

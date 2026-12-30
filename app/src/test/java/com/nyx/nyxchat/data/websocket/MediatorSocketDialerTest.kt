package com.nyx.nyxchat.data.websocket

import com.nyx.nyxchat.data.tor.FakeSocksServer
import com.nyx.nyxchat.data.tor.MainOnionRoute
import com.nyx.nyxchat.data.tor.MainRouteFixture
import com.nyx.nyxchat.data.tor.MediatorRoute
import com.nyx.nyxchat.data.tor.OnionFixtures
import com.nyx.nyxchat.data.tor.TorStatus
import com.nyx.nyxchat.data.tor.routeStore
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The dialers of the main socket: the onion one goes to `ws://<onion host>/ws` through Tor's SOCKS
 * port on the main socket's own key, waits for Tor and gives no dial while it is not ready, and the
 * routing one picks by the person's choice at each dial and gives the onion route back when the
 * clearnet is dialled.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MediatorSocketDialerTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val closers = mutableListOf<AutoCloseable>()
    private val origin = MockWebServer().also { closers += AutoCloseable { it.close() } }

    @After
    fun tearDown() {
        closers.forEach { it.close() }
    }

    private fun kotlinx.coroutines.test.TestScope.fixture(proxyPort: Int = 1) = MainRouteFixture(folder.root, proxyPort, scope = CoroutineScope(StandardTestDispatcher(testScheduler)))

    // the onion dial

    /** A dial of [attempt] on [f]'s onion route, with Tor reporting ready once the client was started. */
    private suspend fun readyDial(f: MainRouteFixture, attempt: Int, dialer: MediatorSocketDialer = OnionMediatorDialer(f.route)): MediatorDial = coroutineScope {
        val dial = async { dialer.prepare(attempt) }
        while (f.engine.listener == null) delay(5)
        f.engine.emit(TorStatus.Ready)
        dial.await()!!
    }

    @Test
    fun `the onion dial opens ws on the onion host's path 80 through Tor, on the main socket key, with the name unresolved`() {
        origin.enqueue(MockResponse.Builder().webSocketUpgrade(object : WebSocketListener() {}).build())
        origin.start()
        val proxy = FakeSocksServer(origin.port).also { closers += it }
        val opened = CountDownLatch(1)
        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) = opened.countDown()
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = opened.countDown()
        }
        val f = MainRouteFixture(folder.root, proxy.port, scope = CoroutineScope(Dispatchers.Default))

        val socket = runBlocking {
            val dial = readyDial(f, 0)
            assertEquals(MediatorRoute.ONION, dial.route)
            dial.open(listener)
        }

        assertTrue(opened.await(5, TimeUnit.SECONDS))
        socket.cancel()
        assertEquals(listOf(MainOnionRoute.KEY_SOCKET), f.ports.opened.toList())
        val upgrade = origin.takeRequest(5, TimeUnit.SECONDS)!!
        assertEquals("/ws", upgrade.url.encodedPath)
        val connect = proxy.requests.single()
        assertEquals("the name travels unresolved", 3, connect.addressType)
        assertEquals(OnionFixtures.LIVE, connect.host)
        assertEquals(80, connect.port)
    }

    @Test
    fun `a failed attempt is followed by the next onion host`() {
        val proxy = FakeSocksServer().also { closers += it }
        val f = MainRouteFixture(folder.root, proxy.port, scope = CoroutineScope(Dispatchers.Default))

        runBlocking {
            for (attempt in 0..2) {
                val socket = readyDial(f, attempt).open(object : WebSocketListener() {})
                val deadline = System.currentTimeMillis() + 5_000
                while (proxy.requests.size < attempt + 1 && System.currentTimeMillis() < deadline) delay(10)
                socket.cancel()
            }
        }

        assertEquals(listOf(OnionFixtures.LIVE, OnionFixtures.SPARE, OnionFixtures.LIVE), proxy.requests.map { it.host })
    }

    @Test
    fun `with Tor not ready the onion dial says so, gives no socket, and nothing falls back`() = runTest {
        val f = fixture()
        val dialer = OnionMediatorDialer(f.route)

        val dial = async { runCatching { dialer.prepare(0) }.exceptionOrNull() }
        runCurrent()
        advanceTimeBy(com.nyx.nyxchat.constants.AppConstants.Mediator.ONION_TOR_WAIT_MS + 1)

        assertTrue(dial.await() is RouteNotReadyException)
        assertEquals("no port was opened, so no socket could be", emptyList<String>(), f.ports.opened.toList())
    }

    @Test
    fun `a Tor that cannot be started is a failed try, which backs off`() = runTest {
        val f = fixture()
        f.engine.startFailure = com.nyx.nyxchat.data.tor.TorEngineException("client_init")

        val dial = async { OnionMediatorDialer(f.route).prepare(0) }
        runCurrent()
        advanceTimeBy(com.nyx.nyxchat.constants.AppConstants.Mediator.ONION_TOR_WAIT_MS + 1)

        assertNull(dial.await())
    }

    // the routing dialer

    private class ScriptedDialer(val route: MediatorRoute) : MediatorSocketDialer {
        val prepares = mutableListOf<Int>()
        var released = 0
        var ended = 0

        override suspend fun prepare(attempt: Int): MediatorDial? {
            prepares += attempt
            return object : MediatorDial {
                override val route = this@ScriptedDialer.route
                override fun open(listener: WebSocketListener): WebSocket = throw UnsupportedOperationException()
            }
        }

        override fun onAuthenticated() = Unit

        override fun endSession() {
            ended++
        }

        override suspend fun release() {
            released++
        }
    }

    @Test
    fun `the routing dialer dials the route the person chose, at each dial`() = runTest {
        val store = routeStore()
        val clearnet = ScriptedDialer(MediatorRoute.CLEARNET)
        val onion = ScriptedDialer(MediatorRoute.ONION)
        val dialer = RoutedMediatorDialer(store, clearnet, onion)

        assertEquals(MediatorRoute.CLEARNET, dialer.prepare(0)!!.route)
        store.setLevel(PrivacyLevel.TOR)
        assertEquals(MediatorRoute.ONION, dialer.prepare(1)!!.route)
        store.setLevel(PrivacyLevel.STANDARD)
        assertEquals(MediatorRoute.CLEARNET, dialer.prepare(2)!!.route)

        assertEquals(listOf(0, 2), clearnet.prepares)
        assertEquals(listOf(1), onion.prepares)
    }

    @Test
    fun `an unreadable setting dials the onion route, never the clearnet`() = runTest {
        val prefs = com.nyx.nyxchat.data.tor.FakeKeyValueStore().also { it.readFails = true }
        val store = com.nyx.nyxchat.data.tor.MediatorRouteStore(prefs)
        val clearnet = ScriptedDialer(MediatorRoute.CLEARNET)
        val dialer = RoutedMediatorDialer(store, clearnet, ScriptedDialer(MediatorRoute.ONION))

        assertEquals(MediatorRoute.ONION, dialer.prepare(0)!!.route)

        assertEquals(emptyList<Int>(), clearnet.prepares)
    }

    @Test
    fun `a clearnet dial first gives back what the onion route still holds`() = runTest {
        val clearnet = ScriptedDialer(MediatorRoute.CLEARNET)
        val onion = ScriptedDialer(MediatorRoute.ONION)
        val dialer = RoutedMediatorDialer(routeStore(), clearnet, onion)

        dialer.prepare(0)

        assertEquals(1, onion.released)
    }

    @Test
    fun `an onion dial releases nothing, and the end of a session reaches the onion route`() = runTest {
        val onion = ScriptedDialer(MediatorRoute.ONION)
        val dialer = RoutedMediatorDialer(routeStore(torForAll = true), ScriptedDialer(MediatorRoute.CLEARNET), onion)

        dialer.prepare(0)
        dialer.endSession()

        assertEquals(0, onion.released)
        assertEquals(1, onion.ended)
    }

    @Test
    fun `a socket that authenticated is heard by the onion route through the routing dialer, which keeps its port`() = runTest {
        val f = fixture()
        val dialer = RoutedMediatorDialer(routeStore(torForAll = true), ScriptedDialer(MediatorRoute.CLEARNET), OnionMediatorDialer(f.route))

        readyDial(f, 0, dialer)
        dialer.prepare(0)
        dialer.onAuthenticated()
        dialer.prepare(0)

        assertEquals(emptyList<String>(), f.ports.closed.toList())
    }

    // the clearnet dial

    @Test
    fun `a release build dials no host a pin does not name, and a debug one dials any`() = runTest {
        val client = OkHttpClient.Builder().build()

        assertNull(ClearnetMediatorDialer(client, "wss://unpinned.example/ws", requirePinned = true).prepare(0))
        assertNotNull(ClearnetMediatorDialer(client, "ws://localhost:1/ws", requirePinned = false).prepare(0))
    }
}

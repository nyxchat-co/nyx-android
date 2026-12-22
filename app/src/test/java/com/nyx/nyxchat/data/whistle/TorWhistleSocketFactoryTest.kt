package com.nyx.nyxchat.data.whistle

import com.nyx.nyxchat.data.tor.FakeSocksServer
import com.nyx.nyxchat.data.tor.OnionFixtures
import com.nyx.nyxchat.data.tor.TorHttp
import com.nyx.nyxchat.data.tor.TorNotRunningException
import com.nyx.nyxchat.data.tor.TorPort
import com.nyx.nyxchat.data.tor.TorPorts
import com.nyx.nyxchat.data.tor.fakeSocksLogin
import com.nyx.nyxchat.data.tor.nativeIsolationKey
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * [TorWhistleSocketFactory]: a whistle's socket goes into Tor's SOCKS port under the whistle DID's
 * own isolation key, to the baked onion host (the next host after a failed dial), unresolved, with
 * the fixed headers, and giving the whistle up gives its port back. The proxy is a real loopback
 * SOCKS5 listener in front of a MockWebServer.
 */
class TorWhistleSocketFactoryTest {

    private val closers = mutableListOf<AutoCloseable>()
    private val origin = MockWebServer().also { closers += AutoCloseable { it.close() } }

    private class RecordingPorts(private val port: Int) : TorPorts {
        val opened = CopyOnWriteArrayList<String>()
        val closed = CopyOnWriteArrayList<String>()
        var running = true

        override suspend fun openPort(isolationKey: String): TorPort {
            if (!running) throw TorNotRunningException()
            opened += isolationKey
            return TorPort(port, 1, nativeIsolationKey(isolationKey))
        }

        override fun closePort(isolationKey: String) {
            closed += isolationKey
        }

        override fun isCurrent(port: TorPort): Boolean = running
        override fun socksLogin(port: TorPort) = fakeSocksLogin(port)
    }

    @After
    fun tearDown() {
        closers.forEach { it.close() }
    }

    private fun upgrade(): CountDownLatch {
        val opened = CountDownLatch(1)
        origin.enqueue(
            MockResponse.Builder().webSocketUpgrade(object : WebSocketListener() {}).build(),
        )
        origin.start()
        return opened
    }

    private fun listener(opened: CountDownLatch) = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            opened.countDown()
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            opened.countDown()
        }
    }

    private fun factory(ports: TorPorts) = TorWhistleSocketFactory(TorHttp(ports, OnionFixtures.hosts), OnionFixtures.hosts)

    @Test
    fun `the upgrade goes to the onion host's websocket path through the SOCKS port, with the fixed headers only`() {
        upgrade()
        val proxy = FakeSocksServer(origin.port).also { closers += it }
        val ports = RecordingPorts(proxy.port)
        val opened = CountDownLatch(1)

        val socket = runBlocking { factory(ports).open(WHISTLE_DID, 0, listener(opened)) }
        assertTrue(opened.await(5, TimeUnit.SECONDS))
        socket.cancel()

        val request = origin.takeRequest(5, TimeUnit.SECONDS)!!
        assertEquals("/ws", request.url.encodedPath)
        assertEquals("nyx", request.headers["User-Agent"])
        assertEquals("en", request.headers["Accept-Language"])
        val connect = proxy.requests.single()
        assertEquals("the name travels unresolved", 3, connect.addressType)
        assertEquals(OnionFixtures.LIVE, connect.host)
        assertEquals(80, connect.port)
    }

    @Test
    fun `the whistle DID is the isolation key of its port, and nothing else is`() {
        upgrade()
        val proxy = FakeSocksServer(origin.port).also { closers += it }
        val ports = RecordingPorts(proxy.port)

        runBlocking { factory(ports).open(WHISTLE_DID, 0, listener(CountDownLatch(1))) }.cancel()

        assertEquals(listOf(WHISTLE_DID), ports.opened)
    }

    @Test
    fun `a failed dial is followed by the next host`() {
        val proxy = FakeSocksServer().also { closers += it }
        val ports = RecordingPorts(proxy.port)
        val sockets = factory(ports)

        for (attempt in 0..2) {
            val socket = runBlocking { sockets.open(WHISTLE_DID, attempt, listener(CountDownLatch(1))) }
            val deadline = System.currentTimeMillis() + 5_000
            while (proxy.requests.size < attempt + 1 && System.currentTimeMillis() < deadline) Thread.sleep(10)
            socket.cancel()
        }

        assertEquals(listOf(OnionFixtures.LIVE, OnionFixtures.SPARE, OnionFixtures.LIVE), proxy.requests.map { it.host })
    }

    @Test
    fun `with Tor not running nothing is dialled`() {
        val proxy = FakeSocksServer().also { closers += it }
        val ports = RecordingPorts(proxy.port).also { it.running = false }

        assertThrows(TorNotRunningException::class.java) {
            runBlocking { factory(ports).open(WHISTLE_DID, 0, listener(CountDownLatch(1))) }
        }

        assertTrue(proxy.requests.isEmpty())
    }

    @Test
    fun `releasing a whistle gives its port back, once per release`() {
        val ports = RecordingPorts(1)
        val sockets = factory(ports)

        sockets.release(WHISTLE_DID)

        assertEquals(listOf(WHISTLE_DID), ports.closed)
    }

    private companion object {
        const val WHISTLE_DID = "did:peer:2.EzWhistleOwnAccount"
    }
}

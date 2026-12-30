package com.nyx.nyxchat.data.tor

import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

/**
 * [TorHttp]: no request of its clients goes anywhere but into Tor's SOCKS port, the host name travels
 * to the proxy unresolved, and nothing outside the baked onion hosts is dialled. The proxy is a real
 * loopback SOCKS5 listener ([FakeSocksServer]); where a test must prove that nothing was dialled it
 * leaves a canary listener that counts connections.
 */
class TorHttpTest {

    private val host = OnionFixtures.LIVE
    private val servers = mutableListOf<AutoCloseable>()
    private val canary = ServerSocket(0, 50, FakeSocksServer.LOOPBACK_V4).also { servers += it }

    @Volatile
    private var canaryConnections = 0

    @Before
    fun startCanary() {
        Thread {
            while (!canary.isClosed) {
                try {
                    canary.accept().close()
                    canaryConnections++
                } catch (_: IOException) {
                    return@Thread
                }
            }
        }.also { it.isDaemon = true }.start()
    }

    @After
    fun tearDown() {
        servers.forEach { it.close() }
    }

    private fun socks(origin: Int? = null) = FakeSocksServer(origin).also { servers += it }

    /** Ports that are current until [end] is called. */
    private class FakePorts(private val port: Int) : TorPorts {
        var running = true
        override suspend fun openPort(isolationKey: String): TorPort {
            if (!running) throw TorNotRunningException()
            return TorPort(port, 1, nativeIsolationKey(isolationKey))
        }

        override fun closePort(isolationKey: String) = Unit
        override fun isCurrent(port: TorPort): Boolean = running
        override fun socksLogin(port: TorPort) = fakeSocksLogin(port)
    }

    private fun client(ports: TorPorts, hosts: OnionHosts = OnionFixtures.hosts, key: String = "directory"): OkHttpClient = runBlocking { TorHttp.newBuilder(ports, hosts, key).build() }

    private fun get(client: OkHttpClient, url: String) = client.newCall(Request.Builder().url(url).build()).execute()

    // only through the proxy, with the name unresolved

    @Test
    fun `a request reaches the SOCKS port with the onion name as a name, port 80, and is never resolved`() {
        val proxy = socks()
        val client = client(FakePorts(proxy.port))

        assertThrows(IOException::class.java) { get(client, "http://$host/orgs") }

        val request = proxy.requests.single()
        assertEquals("the address type is not DOMAINNAME", 3, request.addressType)
        assertEquals(host, request.host)
        assertEquals(80, request.port)
    }

    @Test
    fun `a request with a name through the tripwire never asks the resolver, and a lookup through it throws`() {
        val client = client(FakePorts(socks().port))

        assertSame("the client's Dns is not the tripwire", TripwireDns, client.dns)
        assertThrows(UnknownHostException::class.java) { client.dns.lookup(host) }
        val failure = assertThrows(IOException::class.java) { get(client, "http://$host/orgs") }
        assertFalse("the resolver was asked: $failure", failure is UnknownHostException)
    }

    @Test
    fun `the client's route is the SOCKS proxy on the IPv4 loopback literal and nothing else`() {
        val client = client(FakePorts(4242))

        val proxy = client.proxy!!
        val address = proxy.address() as InetSocketAddress
        assertEquals(Proxy.Type.SOCKS, proxy.type())
        assertEquals(4242, address.port)
        // navia-tor listens on 127.0.0.1 only, and Android's getLoopbackAddress() is ::1; the literal is never resolved
        assertTrue("not IPv4: ${address.address}", address.address is java.net.Inet4Address)
        assertEquals("127.0.0.1", address.hostString)
        assertFalse(address.isUnresolved)
    }

    @Test
    fun `with the SOCKS port dead the request fails to connect to it, and does not fall back to a lookup or a direct dial`() {
        val dead = ServerSocket(0, 1, FakeSocksServer.LOOPBACK_V4).use { it.localPort }
        val client = client(FakePorts(dead))

        val failure = assertThrows(IOException::class.java) { get(client, "http://$host/orgs") }

        assertTrue("not a connection failure: $failure", failure is java.net.ConnectException || failure is java.net.SocketException)
    }

    @Test
    fun `a request through a working tunnel is answered, with the fixed headers and not the caller's`() {
        val origin = MockWebServer().also { servers += AutoCloseable { it.close() } }
        origin.enqueue(MockResponse.Builder().body("directory").build())
        origin.start()
        val proxy = socks(origin.port)
        val client = client(FakePorts(proxy.port))

        val response = client.newCall(
            Request.Builder().url("http://$host/orgs").header("User-Agent", "okhttp/5").header("Accept-Language", "sr-RS").build(),
        ).execute()

        assertEquals("directory", response.body.string())
        val seen = origin.takeRequest(5, TimeUnit.SECONDS)!!
        assertEquals("nyx", seen.headers["User-Agent"])
        assertEquals("en", seen.headers["Accept-Language"])
        assertEquals(1, proxy.requests.size)
    }

    // the allow-list

    @Test
    fun `a request to a host that is not baked is refused before any connection, the proxy included`() {
        val proxy = socks()
        val client = client(FakePorts(proxy.port))

        listOf(
            "http://${OnionFixtures.THIRD}/orgs",
            "http://www.$host/orgs",
            "http://x.$host/orgs",
            "http://mediator.nyxchat.co/orgs",
            "http://127.0.0.1:${canary.localPort}/orgs",
            "http://localhost/orgs",
            "http://203.0.113.9/orgs",
        ).forEach { url ->
            assertThrows(url, OnionDialRefusedException::class.java) { get(client, url) }
        }
        assertEquals(emptyList<FakeSocksServer.Request>(), proxy.requests.toList())
        assertEquals(0, canaryConnections)
    }

    @Test
    fun `a request over https or to another port is refused`() {
        val proxy = socks()
        val client = client(FakePorts(proxy.port))

        listOf("https://$host/orgs", "http://$host:8080/orgs", "http://$host:443/orgs", "https://$host:80/orgs").forEach { url ->
            assertThrows(url, OnionDialRefusedException::class.java) { get(client, url) }
        }
        assertEquals(emptyList<FakeSocksServer.Request>(), proxy.requests.toList())
    }

    @Test
    fun `a WebSocket to the onion host takes the same path`() {
        val proxy = socks()
        val client = client(FakePorts(proxy.port))
        val failed = java.util.concurrent.CountDownLatch(1)

        client.newWebSocket(
            Request.Builder().url("ws://$host/ws").build(),
            object : okhttp3.WebSocketListener() {
                override fun onFailure(webSocket: okhttp3.WebSocket, t: Throwable, response: okhttp3.Response?) {
                    failed.countDown()
                }
            },
        )

        assertTrue(failed.await(5, TimeUnit.SECONDS))
        assertEquals(host, proxy.requests.single().host)
        assertEquals(3, proxy.requests.single().addressType)
    }

    @Test
    fun `a WebSocket to a host that is not baked is refused`() {
        val proxy = socks()
        val client = client(FakePorts(proxy.port))
        val failure = java.util.concurrent.atomic.AtomicReference<Throwable>()
        val failed = java.util.concurrent.CountDownLatch(1)

        client.newWebSocket(
            Request.Builder().url("ws://mediator.nyxchat.co/ws").build(),
            object : okhttp3.WebSocketListener() {
                override fun onFailure(webSocket: okhttp3.WebSocket, t: Throwable, response: okhttp3.Response?) {
                    failure.set(t)
                    failed.countDown()
                }
            },
        )

        assertTrue(failed.await(5, TimeUnit.SECONDS))
        assertTrue(failure.get() is OnionDialRefusedException)
        assertEquals(emptyList<FakeSocksServer.Request>(), proxy.requests.toList())
    }

    @Test
    fun `a redirect is not followed, not even to another baked host`() {
        val origin = MockWebServer().also { servers += AutoCloseable { it.close() } }
        origin.enqueue(MockResponse.Builder().code(302).addHeader("Location", "http://${OnionFixtures.SPARE}/other").build())
        origin.start()
        val proxy = socks(origin.port)
        val client = client(FakePorts(proxy.port))

        val response = get(client, "http://$host/orgs")

        assertEquals(302, response.code)
        assertEquals(1, proxy.requests.size)
        assertEquals(host, proxy.requests.single().host)
    }

    @Test
    fun `a build with no onion host refuses every request`() {
        val client = client(FakePorts(socks().port), OnionHosts.NONE)

        assertThrows(OnionDialRefusedException::class.java) { get(client, "http://$host/orgs") }
    }

    // the session

    @Test
    fun `a client of an ended Tor session refuses every request`() {
        val proxy = socks()
        val ports = FakePorts(proxy.port)
        val client = client(ports)
        ports.running = false

        assertThrows(OnionDialRefusedException::class.java) { get(client, "http://$host/orgs") }

        assertEquals(emptyList<FakeSocksServer.Request>(), proxy.requests.toList())
    }

    @Test
    fun `a client whose port number another key got meanwhile refuses every request`() {
        val proxy = socks()
        val ports = FakePorts(proxy.port)
        val old = client(ports, key = "whistle-a")
        client(ports, key = "whistle-b")

        assertThrows(OnionDialRefusedException::class.java) { get(old, "http://$host/orgs") }

        assertEquals(emptyList<FakeSocksServer.Request>(), proxy.requests.toList())
    }

    @Test
    fun `an older client of the same key still goes through its port`() {
        val proxy = socks()
        val ports = FakePorts(proxy.port)
        val old = client(ports)
        client(ports)

        runCatching { get(old, "http://$host/orgs") }

        assertEquals(1, proxy.requests.size)
    }

    @Test
    fun `no client without a running Tor`() {
        val ports = FakePorts(1).also { it.running = false }

        assertThrows(TorNotRunningException::class.java) { client(ports) }
    }

    @Test
    fun `a blank isolation key is refused`() {
        assertThrows(IllegalArgumentException::class.java) { client(FakePorts(1), key = " ") }
    }

    // nothing shared

    @Test
    fun `a client shares no pool, dispatcher, cookies or cache, with another one or the app's`() {
        val app = OkHttpClient()
        val a = client(FakePorts(1111), key = "whistle-a")
        val b = client(FakePorts(2222), key = "whistle-b")

        assertNotNull(a.connectionPool)
        assertFalse(a.connectionPool === b.connectionPool)
        assertFalse(a.connectionPool === app.connectionPool)
        assertFalse(a.dispatcher === b.dispatcher)
        assertSame(CookieJar.NO_COOKIES, a.cookieJar)
        assertNull(a.cache)
        assertFalse(a.followRedirects)
        assertFalse(a.followSslRedirects)
        assertFalse(a.retryOnConnectionFailure)
        assertEquals(2222, (b.proxy!!.address() as InetSocketAddress).port)
    }

    @Test
    fun `the isolation key goes to the port opener as given`() {
        val keys = mutableListOf<String>()
        val ports = object : TorPorts {
            override suspend fun openPort(isolationKey: String): TorPort = TorPort(9, 1, "k").also { keys += isolationKey }
            override fun closePort(isolationKey: String) = Unit
            override fun isCurrent(port: TorPort) = true
            override fun socksLogin(port: TorPort) = fakeSocksLogin(port)
        }

        client(ports, key = "did:peer:whistle")

        assertEquals(listOf("did:peer:whistle"), keys)
    }

    @Test
    fun `release gives the port of the key back`() {
        val closed = mutableListOf<String>()
        val ports = object : TorPorts {
            override suspend fun openPort(isolationKey: String): TorPort = TorPort(9, 1, "k")
            override fun closePort(isolationKey: String) {
                closed += isolationKey
            }

            override fun isCurrent(port: TorPort) = true
            override fun socksLogin(port: TorPort) = fakeSocksLogin(port)
        }

        TorHttp(ports, OnionFixtures.hosts).release("did:peer:whistle")

        assertEquals(listOf("did:peer:whistle"), closed)
    }

    // the policy itself

    @Test
    fun `the dial policy names no host in its reasons`() {
        val url = okhttp3.HttpUrl.Builder().scheme("http").host("secret.example").build()

        val reason = OnionDialPolicy.refusal(url, OnionFixtures.hosts)!!

        assertFalse(reason.contains("secret.example"))
    }
}

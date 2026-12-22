package com.nyx.nyxchat.data.tor

import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.net.Authenticator
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The login of the SOCKS ports: a real [TorController] on a [FakeTorEngine], a real [TorHttp], and for
 * every port a real loopback listener that wants what navia-tor 2.4.0 wants ([FakeSocksServer]:
 * username/password, the session's secret as the password). What the clients log in with is read
 * off the listener, not off the code that builds it.
 */
class TorSocksCredentialsTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val closers = CopyOnWriteArrayList<AutoCloseable>()
    private val origin = MockWebServer().also { closers += AutoCloseable { it.close() } }
    private val engine = FakeTorEngine()
    private val controller by lazy { torControllerOf(engine, TorDirectories.under(folder.root), OnionFixtures.hosts) }
    private val torHttp by lazy { TorHttp(controller, OnionFixtures.hosts) }

    /** One listener per port the engine opens, with the secret of the session that opened it. */
    private val listeners = CopyOnWriteArrayList<FakeSocksServer>()

    private val url = "http://${OnionFixtures.LIVE}/orgs"

    @Before
    fun listenPerPort() {
        origin.start()
        engine.portOf = { listen(engine.secret!!).port }
    }

    @After
    fun tearDown() {
        closers.forEach { it.close() }
    }

    private fun listen(secret: String): FakeSocksServer = FakeSocksServer(origin.port, secret).also {
        listeners += it
        closers += it
    }

    private fun answer(times: Int = 1) = repeat(times) { origin.enqueue(MockResponse.Builder().body("ok").build()) }

    private fun client(key: String): OkHttpClient = runBlocking { torHttp.client(key) }

    private fun get(client: OkHttpClient): Int = client.newCall(Request.Builder().url(url).build()).execute().use { it.code }

    private fun started() = runBlocking { controller.start({ TorBridgeChoice() }) }

    // the right login

    @Test
    fun `a request logs in with the isolation key as the username and the session's secret as the password`() {
        started()
        answer()

        val code = get(client("did:peer:whistle-1"))

        assertEquals(200, code)
        assertEquals(listOf(FakeSocksServer.Login(nativeIsolationKey("did:peer:whistle-1"), true)), listeners.single().logins.toList())
        assertEquals(OnionFixtures.LIVE, listeners.single().requests.single().host)
    }

    @Test
    fun `two isolation keys log in under two usernames, each on its own port`() {
        started()
        answer(2)
        val first = client("did:peer:whistle-1")
        val second = client("directory")

        get(first)
        get(second)

        assertEquals(2, listeners.size)
        val usernames = listeners.map { it.logins.single().username }
        assertEquals(listOf(nativeIsolationKey("did:peer:whistle-1"), nativeIsolationKey("directory")), usernames)
        assertTrue(listeners.all { it.logins.single().accepted })
    }

    @Test
    fun `clients of several keys connect at once, and none is given another's username`() {
        started()
        val keys = listOf("whistle-a", "whistle-b", "whistle-c", "directory")
        val clients = keys.associateWith { client(it) }
        val rounds = 6
        answer(keys.size * rounds)
        val pool = Executors.newFixedThreadPool(keys.size * 2)
        closers += AutoCloseable { pool.shutdownNow() }
        val done = CountDownLatch(keys.size * rounds)
        val failures = CopyOnWriteArrayList<Throwable>()

        repeat(rounds) {
            keys.forEach { key ->
                pool.execute {
                    try {
                        get(clients.getValue(key))
                    } catch (e: Throwable) {
                        failures += e
                    } finally {
                        done.countDown()
                    }
                }
            }
        }

        assertTrue("the requests did not finish", done.await(30, TimeUnit.SECONDS))
        assertEquals(emptyList<Throwable>(), failures.toList())
        assertEquals(keys.size, listeners.size)
        listeners.forEachIndexed { index, listener ->
            val expected = nativeIsolationKey(keys[index])
            assertTrue("a port saw another key: ${listener.logins.map { it.username }}", listener.logins.isNotEmpty() && listener.logins.all { it.username == expected && it.accepted })
        }
    }

    // refused logins

    @Test
    fun `a port that wants another secret refuses the client before any request is read`() {
        started()
        val wrong = listen("0".repeat(FakeTorEngine.SECRET_LENGTH))
        engine.portOf = { wrong.port }

        val failure = assertThrows(IOException::class.java) { get(client("whistle-1")) }

        assertEquals(listOf(FakeSocksServer.Login(nativeIsolationKey("whistle-1"), false)), wrong.logins.toList())
        assertEquals(emptyList<FakeSocksServer.Request>(), wrong.requests.toList())
        assertEquals(0, origin.requestCount)
        assertFalse("the secret is in the failure: $failure", failure.stackTraceToString().contains(engine.secret!!))
    }

    @Test
    fun `a client that holds no registered login is refused, with no credentials of ours`() {
        started()
        val listener = listen(engine.secret!!)
        val bare = OkHttpClient.Builder()
            .proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress(FakeSocksServer.LOOPBACK_V4, listener.port)))
            .dns(TripwireDns)
            .build()

        assertThrows(IOException::class.java) { get(bare) }

        assertTrue("a login was accepted", listener.logins.none { it.accepted })
        assertEquals(emptyList<FakeSocksServer.Request>(), listener.requests.toList())
    }

    @Test
    fun `a released key's client is refused by the port, and nothing is left to log in with`() {
        started()
        answer()
        val released = client("whistle-1")
        get(released)
        val port = listeners.single().port

        torHttp.release("whistle-1")

        assertNull("the login of a closed key is still given", requestLogin(port))
        // The pooled tunnel is already logged in: drop it, so the next request has to dial the port again
        released.connectionPool.evictAll()
        // The listener still runs, so the client dials it, and with no login to give it cannot get through
        val failure = runCatching { get(released) }.exceptionOrNull()
        assertTrue("the request of a released key went on: $failure", failure is IOException)
        // With no authenticator entry the JDK offers the login it makes up itself (the OS user name, an empty password)
        val logins = listeners.single().logins.toList()
        assertEquals("the released key did not dial the port again: $logins", 2, logins.size)
        assertEquals(FakeSocksServer.Login(nativeIsolationKey("whistle-1"), true), logins.first())
        assertFalse("the released key logged in again", logins.last().accepted)
        assertFalse("the released key's username was given again", logins.last().username == nativeIsolationKey("whistle-1"))
        assertEquals("a request went through the port", 1, listeners.single().requests.size)
        assertEquals("the request of a released key reached the origin", 1, origin.requestCount)
    }

    // the secret is the session's

    @Test
    fun `the secret is new after a restart, and a client reads it afresh at each connection`() {
        started()
        val first = engine.secret!!
        val firstPort = runBlocking { controller.openPort("whistle-1") }
        runBlocking { controller.stop() }
        started()
        val second = engine.secret!!
        val secondPort = runBlocking { controller.openPort("whistle-1") }

        assertFalse("the secret did not change", first == second)
        assertEquals(second, String(controller.socksLogin(secondPort).password))
        assertEquals(nativeIsolationKey("whistle-1"), controller.socksLogin(secondPort).userName)
        assertThrows(TorNotRunningException::class.java) { controller.socksLogin(firstPort) }
    }

    @Test
    fun `a client of the second session logs in with the second secret on a port that still wants the first`() {
        started()
        val stale = listen(engine.secret!!)
        runBlocking { controller.stop() }
        started()
        engine.portOf = { stale.port }

        assertThrows(IOException::class.java) { get(client("whistle-1")) }

        // The client sent the new secret: a login cached from the first session would have been accepted
        assertEquals(listOf(FakeSocksServer.Login(nativeIsolationKey("whistle-1"), false)), stale.logins.toList())
    }

    @Test
    fun `a client of an ended session dials nothing and the authenticator gives no login`() {
        started()
        answer()
        val old = client("whistle-1")
        get(old)
        val port = listeners.single().port
        assertNotNull(requestLogin(port))

        runBlocking { controller.stop() }

        assertNull("a login is given for an ended session", requestLogin(port))
        val dialled = listeners.single().logins.size
        assertThrows(OnionDialRefusedException::class.java) { get(old) }
        assertEquals(dialled, listeners.single().logins.size)
    }

    @Test
    fun `the engine has no secret without a session`() {
        assertThrows(TorEngineException::class.java) { engine.proxySecret() }
        started()
        assertEquals(FakeTorEngine.SECRET_LENGTH, engine.proxySecret().length)
        runBlocking { controller.wipe() }
        assertEquals("not_started", assertThrows(TorEngineException::class.java) { engine.proxySecret() }.code)
    }

    // only for Tor

    @Test
    fun `the login is given for a SOCKS5 request to a registered port on the IPv4 loopback, and for nothing else`() {
        started()
        answer()
        get(client("whistle-1"))
        val port = listeners.single().port
        val loopback = FakeSocksServer.LOOPBACK_V4
        val elsewhere = InetAddress.getByAddress(byteArrayOf(10, 0, 0, 5))

        assertNotNull("not given to Tor's own port", Authenticator.requestPasswordAuthentication("127.0.0.1", loopback, port, "SOCKS5", "SOCKS authentication", null))
        assertNull("given to another host on the same port number", Authenticator.requestPasswordAuthentication("10.0.0.5", elsewhere, port, "SOCKS5", "SOCKS authentication", null))
        assertNull("given to a host that was not looked up", Authenticator.requestPasswordAuthentication("proxy.example", null, port, "SOCKS5", "SOCKS authentication", null))
        assertNull("given to an unregistered port", Authenticator.requestPasswordAuthentication("127.0.0.1", loopback, port + 1, "SOCKS5", "SOCKS authentication", null))
        assertNull("given to an HTTP proxy login", Authenticator.requestPasswordAuthentication("127.0.0.1", loopback, port, "http", "proxy", "basic"))
        assertNull("given to an HTTP server login", Authenticator.requestPasswordAuthentication("127.0.0.1", loopback, port, "http", "realm", "basic", null, Authenticator.RequestorType.SERVER))
        assertNull("given to SOCKS4", Authenticator.requestPasswordAuthentication("127.0.0.1", loopback, port, "SOCKS4", "SOCKS authentication", null))
    }

    @Test
    fun `the dead entries of an ended session are dropped when the next port registers`() {
        started()
        val first = runBlocking { controller.openPort("whistle-1") }
        TorSocksCredentials.register(controller, first)
        runBlocking { controller.stop() }
        started()
        val second = runBlocking { controller.openPort("whistle-1") }

        TorSocksCredentials.register(controller, second)

        assertNull("the port of the ended session is still registered", requestLogin(first.number))
        assertNotNull(requestLogin(second.number))
    }

    private fun requestLogin(port: Int) = Authenticator.requestPasswordAuthentication("127.0.0.1", FakeSocksServer.LOOPBACK_V4, port, "SOCKS5", "SOCKS authentication", null)
}

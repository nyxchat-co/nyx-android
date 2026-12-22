package com.nyx.nyxchat.data.directory

import com.nyx.nyxchat.data.attachments.transfer.InMemoryAutoDownloadPreferences
import com.nyx.nyxchat.data.tor.FakeSocksServer
import com.nyx.nyxchat.data.tor.FakeTorEngine
import com.nyx.nyxchat.data.tor.OnionFixtures
import com.nyx.nyxchat.data.tor.OnionHosts
import com.nyx.nyxchat.data.tor.TorBridgeChoice
import com.nyx.nyxchat.data.tor.TorBridgeStore
import com.nyx.nyxchat.data.tor.TorDirectories
import com.nyx.nyxchat.data.tor.TorEngineException
import com.nyx.nyxchat.data.tor.TorHold
import com.nyx.nyxchat.data.tor.TorHttp
import com.nyx.nyxchat.data.tor.TorNotRunningException
import com.nyx.nyxchat.data.tor.TorPort
import com.nyx.nyxchat.data.tor.TorPorts
import com.nyx.nyxchat.data.tor.TorStatus
import com.nyx.nyxchat.data.tor.fakeSocksLogin
import com.nyx.nyxchat.data.tor.nativeIsolationKey
import com.nyx.nyxchat.data.tor.torControllerOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * [TorDirectoryTransport] (`docs/protocols/whistles.md`, "Signed directory"): every directory and logo request is made on
 * a [TorHttp] client of the fixed key `nyx-directory`, to the onion hosts in order, through the
 * SOCKS port with the name unresolved; a Tor that is not ready, a build without a host and a
 * refused port are an [IOException] and send nothing. The SOCKS proxy is a local stand-in.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TorDirectoryTransportTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val servers = mutableListOf<AutoCloseable>()

    @After
    fun tearDown() {
        servers.forEach { it.close() }
    }

    private class RecordingPorts(private val port: Int, private val failure: Exception? = null) : TorPorts {
        val keys = mutableListOf<String>()
        override suspend fun openPort(isolationKey: String): TorPort {
            keys += isolationKey
            failure?.let { throw it }
            return TorPort(port, 1, nativeIsolationKey(isolationKey))
        }

        override fun closePort(isolationKey: String) = Unit
        override fun isCurrent(port: TorPort): Boolean = true
        override fun socksLogin(port: TorPort) = fakeSocksLogin(port)
    }

    private fun socks(origin: Int? = null) = FakeSocksServer(origin).also { servers += it }

    private fun transport(ports: TorPorts, hosts: OnionHosts = OnionFixtures.hosts, ready: Boolean = true, retryPauses: List<Long> = emptyList()) = TorDirectoryTransport(TorHttp(ports, hosts), hosts, { ready }, retryPauses)

    @Test
    fun `should GET from the first onion host through Tor on the directory's own isolation key`() = runBlocking {
        val origin = MockWebServer().also { servers += AutoCloseable { it.close() } }
        origin.enqueue(MockResponse.Builder().body("signed").build())
        origin.start()
        val proxy = socks(origin.port)
        val ports = RecordingPorts(proxy.port)

        val body = transport(ports).get("/orgs?x=1", mapOf("If-None-Match" to "\"v1\"")) { it.body.string() }

        assertEquals("signed", body)
        assertEquals(listOf("nyx-directory"), ports.keys)
        val connect = proxy.requests.single()
        assertEquals(3, connect.addressType)
        assertEquals(OnionFixtures.LIVE, connect.host)
        assertEquals(80, connect.port)
        val seen = origin.takeRequest(5, TimeUnit.SECONDS)!!
        assertEquals("/orgs?x=1", seen.target)
        assertEquals("\"v1\"", seen.headers["If-None-Match"])
        assertEquals("nyx", seen.headers["User-Agent"])
    }

    @Test
    fun `should start Tor with the saved bridges, awake, and hold it for the directory past the Tor screen's release`() = runTest {
        // Given - Snowflake saved, and a real controller over a scripted client
        val engine = FakeTorEngine()
        val controller = torControllerOf(engine, TorDirectories.under(folder.root), OnionFixtures.hosts)
        val bridges = TorBridgeStore(InMemoryAutoDownloadPreferences()).apply { save(TorBridgeChoice()) }
        controller.hold(TorHold.SETTINGS)

        // When - a request that has to wait for Tor
        val ready = async { TorDirectoryTransport.readyOf(controller, bridges) }
        runCurrent()
        engine.emit(TorStatus.Ready)

        // Then - it started once, direct first
        assertTrue(ready.await())
        assertEquals(1, engine.started.size)

        // When - the person leaves the Tor screen
        controller.release(TorHold.SETTINGS)

        // Then - Tor goes on for the list that is being fetched
        assertEquals(TorStatus.Ready, controller.status.value)
        assertEquals(1, engine.started.size)
    }

    @Test
    fun `should not restart a Tor that runs with the saved bridges when the directory asks for it`() = runTest {
        val engine = FakeTorEngine()
        val controller = torControllerOf(engine, TorDirectories.under(folder.root), OnionFixtures.hosts)
        val bridges = TorBridgeStore(InMemoryAutoDownloadPreferences()).apply { save(TorBridgeChoice()) }
        controller.start({ TorBridgeChoice() })
        engine.emit(TorStatus.Ready)

        assertTrue(TorDirectoryTransport.readyOf(controller, bridges))

        assertEquals("no second start", 1, engine.started.size)
    }

    @Test
    fun `should try the next onion host when one cannot be reached, then give up with an IOException`() {
        val proxy = socks(origin = null)

        assertThrows(IOException::class.java) { runBlocking { transport(RecordingPorts(proxy.port)).get("/orgs") { it.code } } }

        assertEquals(listOf(OnionFixtures.LIVE, OnionFixtures.SPARE), proxy.requests.map { it.host })
    }

    @Test
    fun `should go over the hosts again when Tor refuses the dial, and give up after the last pass`() {
        listOf(1 to "signed", 3 to null).forEach { (refusals, expected) ->
            val origin = MockWebServer().also { servers += AutoCloseable { it.close() } }
            origin.enqueue(MockResponse.Builder().body("signed").build())
            origin.start()
            val proxy = socks(origin.port).also { it.refuseNext(refusals) }
            val transport = transport(RecordingPorts(proxy.port), OnionHosts.parse(OnionFixtures.LIVE), retryPauses = listOf(0L, 0L))

            if (expected != null) {
                assertEquals(expected, runBlocking { transport.get("/orgs") { it.body.string() } })
            } else {
                val failure = assertThrows(DirectoryTorException::class.java) { runBlocking { transport.get("/orgs") { it.code } } }
                assertEquals("Tor could not reach the onion service", failure.message)
            }

            assertEquals(if (expected != null) 2 else 3, proxy.requests.size)
        }
    }

    @Test
    fun `should send nothing and open no port while Tor is not ready`() {
        val ports = RecordingPorts(1)

        val failure = assertThrows(DirectoryTorException::class.java) { runBlocking { transport(ports, ready = false).get("/orgs") { it.code } } }

        assertTrue(failure is IOException)
        assertTrue(ports.keys.isEmpty())
    }

    @Test
    fun `should send nothing when the build lists no onion host`() {
        val ports = RecordingPorts(1)

        assertThrows(DirectoryTorException::class.java) { runBlocking { transport(ports, hosts = OnionHosts.NONE).get("/orgs") { it.code } } }

        assertTrue(ports.keys.isEmpty())
    }

    @Test
    fun `should fail as an IOException when Tor stopped or refuses the port`() {
        assertThrows(DirectoryTorException::class.java) { runBlocking { transport(RecordingPorts(1, TorNotRunningException())).get("/orgs") { it.code } } }
        assertThrows(DirectoryTorException::class.java) { runBlocking { transport(RecordingPorts(1, TorEngineException("too_many_ports"))).get("/orgs") { it.code } } }
    }

    @Test
    fun `should end the request at once when the caller is cancelled while the onion service stays silent`() = runBlocking {
        val origin = MockWebServer().also { servers += AutoCloseable { it.close() } }
        origin.enqueue(MockResponse.Builder().headersDelay(30, TimeUnit.SECONDS).body("late").build())
        origin.start()
        val proxy = socks(origin.port)
        val ports = RecordingPorts(proxy.port)

        val request = async(Dispatchers.Default) { transport(ports).get("/orgs") { it.code } }
        assertNotNull(origin.takeRequest(5, TimeUnit.SECONDS))
        request.cancel()

        val failure = withTimeout(5_000) { runCatching { request.await() }.exceptionOrNull() }
        assertTrue("expected a cancellation, got $failure", failure is CancellationException)
        assertEquals("a cancelled request does not go on to the next host", 1, proxy.requests.size)
    }
}

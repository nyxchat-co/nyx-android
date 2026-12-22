package com.nyx.nyxchat.data.network.security

import com.nyx.nyxchat.data.attachments.transfer.BlobHostGuard
import com.nyx.nyxchat.data.attachments.transfer.BlobHttpClientFactory
import com.nyx.nyxchat.data.attachments.transfer.BlobUrlPolicy
import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import com.nyx.nyxchat.data.linkpreview.LinkPreviewFetcher
import com.nyx.nyxchat.data.network.clearnetClient
import com.nyx.nyxchat.data.tor.routeStore
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.CertificatePinner
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * [ClearnetGate], the fail-closed wall of "Use Tor for all chats": while the route is Tor, no
 * clearnet client of the app sends a request, opens a WebSocket or looks up a name, and nothing
 * falls back. Every clearnet client the app builds is exercised against a real local server that
 * counts what reaches it.
 */
class ClearnetGateTest {

    private val server = MockWebServer()
    private val tor = AtomicBoolean(true)
    private val gate = ClearnetGate { tor.get() }
    private val lookups = AtomicInteger()
    private val dns = Dns { name ->
        lookups.incrementAndGet()
        Dns.SYSTEM.lookup(name)
    }

    @Before
    fun setUp() {
        server.start()
    }

    @After
    fun tearDown() {
        server.close()
    }

    private fun url(path: String = "/") = server.url(path).toString()

    private fun OkHttpClient.get(path: String = "/"): Result<Int> = runCatching {
        newCall(Request.Builder().url(url(path)).build()).execute().use { it.code }
    }

    private fun sharedClient(): OkHttpClient = clearnetClient(debug = true, gate = gate).newBuilder().dns(dns).build()

    private fun blobClient(): OkHttpClient = BlobHttpClientFactory.create(
        policy = BlobUrlPolicy(MediatorOriginConfig(server.url("/").toString().trimEnd('/'))),
        pins = BlobHttpClientFactory.BlobPins(CertificatePinner.Builder().build(), enforced = false),
        gate = gate,
        builder = OkHttpClient.Builder().dns(dns),
    )

    private fun linkPreviewClient(): OkHttpClient = LinkPreviewFetcher.newClient(gate = gate, dns = dns, builder = OkHttpClient.Builder())

    private val clients = mapOf<String, () -> OkHttpClient>(
        "the shared client (the mediator socket, the probe, images)" to ::sharedClient,
        "the blob client" to ::blobClient,
        "the link-preview client" to ::linkPreviewClient,
    )

    @Test
    fun `with the route on Tor no clearnet client sends a request or looks up a name`() {
        server.enqueue(MockResponse.Builder().code(200).build())
        tor.set(true)

        clients.forEach { (name, make) ->
            val failure = make().get().exceptionOrNull()

            assertTrue("$name refused with the gate's own error, got $failure", failure is ClearnetRefusedException)
        }

        assertEquals("nothing reached the server", 0, server.requestCount)
        assertEquals("no name was looked up", 0, lookups.get())
    }

    @Test
    fun `the refusal names no host`() {
        val failure = sharedClient().get().exceptionOrNull()!!

        assertFalse(failure.message.orEmpty().contains("localhost"))
        assertFalse(failure.message.orEmpty().contains(server.port.toString()))
    }

    @Test
    fun `a WebSocket upgrade on the shared client fails before it connects`() {
        tor.set(true)
        val failed = CountDownLatch(1)
        val failures = CopyOnWriteArrayList<Throwable>()
        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) = Unit
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                failures += t
                failed.countDown()
            }
        }

        sharedClient().newWebSocket(Request.Builder().url(url("/ws")).build(), listener)

        assertTrue(failed.await(5, TimeUnit.SECONDS))
        assertTrue(failures.single() is ClearnetRefusedException)
        assertEquals(0, server.requestCount)
        assertEquals(0, lookups.get())
    }

    @Test
    fun `with the route on the clearnet the shared client reaches the server`() {
        server.enqueue(MockResponse.Builder().code(200).build())
        tor.set(false)

        val result = sharedClient().get()

        assertEquals(200, result.getOrNull())
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `the blob and link-preview clients pass the gate to their own rules when the route is the clearnet`() {
        tor.set(false)

        // Each has its own guard behind the gate; with the gate open that is what answers, not the gate
        val blob = blobClient().get().exceptionOrNull()
        val preview = linkPreviewClient().get().exceptionOrNull()

        assertFalse("the blob client reached its host guard: $blob", blob is ClearnetRefusedException)
        assertFalse("the link-preview client went past the gate: $preview", preview is ClearnetRefusedException)
    }

    @Test
    fun `a client built before the choice stops with it, and goes on again with the choice turned off`() {
        server.enqueue(MockResponse.Builder().code(200).build())
        server.enqueue(MockResponse.Builder().code(200).build())
        tor.set(false)
        val client = sharedClient()

        assertEquals(200, client.get().getOrNull())
        tor.set(true)
        assertTrue(client.get().exceptionOrNull() is ClearnetRefusedException)
        assertEquals("the client that was already built sent nothing after the flip", 1, server.requestCount)
        tor.set(false)
        assertEquals(200, client.get().getOrNull())
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `the gate is the first interceptor of every clearnet client`() {
        clients.forEach { (name, make) ->
            val first = make().interceptors.first()

            assertTrue("$name: the first interceptor is ${first::class.simpleName}", first is ClearnetGate)
        }
        assertTrue("the host guard of the blob client is behind it", blobClient().interceptors.any { it is BlobHostGuard })
    }

    @Test
    fun `the store decides the gate in production`() {
        val store = routeStore(torForAll = true)
        val production = ClearnetGate(store)
        server.enqueue(MockResponse.Builder().code(200).build())
        val client = OkHttpClient.Builder().addInterceptor(production).build()

        assertTrue(client.get().exceptionOrNull() is ClearnetRefusedException)
        assertThrows(ClearnetRefusedException::class.java) {
            client.newCall(Request.Builder().url(url()).build()).execute().close()
        }
        assertEquals(0, server.requestCount)

        store.setLevel(PrivacyLevel.STANDARD)
        assertEquals(200, client.get().getOrNull())
    }

    @Test
    fun `a store that cannot be read gates every client`() {
        val preferences = com.nyx.nyxchat.data.tor.FakeKeyValueStore().also { it.readFails = true }
        val client = OkHttpClient.Builder().addInterceptor(ClearnetGate(com.nyx.nyxchat.data.tor.MediatorRouteStore(preferences))).build()

        assertTrue(client.get().exceptionOrNull() is ClearnetRefusedException)
        assertEquals(0, server.requestCount)
    }
}

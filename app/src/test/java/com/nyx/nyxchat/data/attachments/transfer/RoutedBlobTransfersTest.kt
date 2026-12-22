package com.nyx.nyxchat.data.attachments.transfer

import com.nyx.nyxchat.data.tor.FakeSocksServer
import com.nyx.nyxchat.data.tor.MainOnionRoute
import com.nyx.nyxchat.data.tor.MainRouteFixture
import com.nyx.nyxchat.data.tor.OnionFixtures
import com.nyx.nyxchat.data.tor.routeStore
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * [RoutedBlobTransfers]: the main account's blob bytes go to the clearnet relay while the route is
 * the clearnet, and to the onion relay on the main blob key while all chats go through Tor, decided
 * at each call. The onion side is a real [TorBlobTransfers] over a real [MainOnionRoute] and a
 * loopback SOCKS proxy in front of a local server.
 */
class RoutedBlobTransfersTest {

    private companion object {
        const val HANDLE = "Zq3k_9LmNoPqRsTuVwXy12"
        const val TOKEN = "ls4mZPN6trddg7k7TcC_39Rly5d0VH5zWJ1BNJo8lEo"
        const val CT_SIZE = 200L
    }

    @get:Rule
    val folder = TemporaryFolder()

    private val closers = mutableListOf<AutoCloseable>()
    private val relay = MockWebServer().also { closers += AutoCloseable { it.close() } }
    private val clearnet: BlobHttpClient = mock()
    private val target = BlobTarget.Relay(HANDLE, TOKEN)
    private val file: File by lazy { folder.newFile("object.nyxb").apply { writeBytes(ByteArray(CT_SIZE.toInt())) } }

    @After
    fun tearDown() {
        closers.forEach { it.close() }
    }

    private lateinit var proxy: FakeSocksServer

    private fun transfers(torForAll: Boolean): Pair<RoutedBlobTransfers, MainRouteFixture> {
        relay.start()
        proxy = FakeSocksServer(relay.port).also { closers += it }
        val fixture = MainRouteFixture(folder.root, proxy.port, scope = CoroutineScope(Dispatchers.Default))
        val store = routeStore(torForAll)
        return RoutedBlobTransfers(store, clearnet, fixture.route, OnionFixtures.hosts) to fixture
    }

    @Test
    fun `on the clearnet the bytes go through the clearnet client and nothing opens a Tor port`() = runBlocking<Unit> {
        val (routed, fixture) = transfers(torForAll = false)
        whenever(clearnet.put(any(), any(), any(), any(), any())).thenReturn(BlobPutResult.Complete)

        val result = routed.put(target, CT_SIZE, file, 0, CT_SIZE)

        assertEquals(BlobPutResult.Complete, result)
        verify(clearnet).put(target, CT_SIZE, file, 0, CT_SIZE)
        assertEquals(emptyList<String>(), fixture.ports.opened.toList())
        assertEquals(0, relay.requestCount)
    }

    @Test
    fun `through Tor the bytes go to the onion host on the main blob key, and the clearnet client is never asked`() = runBlocking<Unit> {
        val (routed, fixture) = transfers(torForAll = true)
        relay.enqueue(MockResponse.Builder().code(200).build())

        val result = routed.put(target, CT_SIZE, file, 0, CT_SIZE)

        assertEquals(BlobPutResult.Complete, result)
        assertEquals(listOf(MainOnionRoute.KEY_BLOB), fixture.ports.opened.toList())
        val request = relay.takeRequest(5, TimeUnit.SECONDS)!!
        assertEquals("/blob/v1/$HANDLE", request.url.encodedPath)
        assertEquals("Bearer $TOKEN", request.headers["Authorization"])
        assertEquals("the onion name travelled unresolved to the SOCKS port", OnionFixtures.LIVE, proxy.requests.first().host)
        verify(clearnet, never()).put(any(), any(), any(), any(), any())
        verify(clearnet, never()).queryUpload(any(), any())
        verify(clearnet, never()).get(any(), any(), any(), any(), any())
    }

    @Test
    fun `a status query and a download go the same way`() = runBlocking<Unit> {
        val (routed, fixture) = transfers(torForAll = true)
        relay.enqueue(MockResponse.Builder().code(308).addHeader("Range", "bytes=0-99").build())
        relay.enqueue(MockResponse.Builder().code(200).body("x".repeat(CT_SIZE.toInt())).build())

        routed.queryUpload(target, CT_SIZE)
        routed.get(target, "blob-id", CT_SIZE, 0, ByteArrayOutputStream())

        assertEquals("one client per call, on the blob key", listOf(MainOnionRoute.KEY_BLOB, MainOnionRoute.KEY_BLOB), fixture.ports.opened.toList())
        assertEquals(2, relay.requestCount)
        verify(clearnet, never()).queryUpload(any(), any())
        verify(clearnet, never()).get(any(), any(), any(), any(), any())
    }

    @Test
    fun `a transfer sends its next range on the route the person chose meanwhile`() = runBlocking<Unit> {
        relay.start()
        proxy = FakeSocksServer(relay.port).also { closers += it }
        val fixture = MainRouteFixture(folder.root, proxy.port, scope = CoroutineScope(Dispatchers.Default))
        val store = routeStore(torForAll = false)
        val routed = RoutedBlobTransfers(store, clearnet, fixture.route, OnionFixtures.hosts)
        whenever(clearnet.put(any(), any(), any(), any(), any())).thenReturn(BlobPutResult.Complete)
        relay.enqueue(MockResponse.Builder().code(200).build())

        routed.put(target, CT_SIZE, file, 0, 100)
        store.setLevel(PrivacyLevel.TOR)
        routed.put(target, CT_SIZE, file, 100, 100)

        verify(clearnet).put(target, CT_SIZE, file, 0, 100)
        assertEquals("only the second range went over Tor", 1, relay.requestCount)
        assertEquals(listOf(MainOnionRoute.KEY_BLOB), fixture.ports.opened.toList())
        assertTrue(relay.takeRequest(5, TimeUnit.SECONDS)!!.headers["Content-Range"]!!.startsWith("bytes 100-199"))
    }
}

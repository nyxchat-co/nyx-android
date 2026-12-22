package com.nyx.nyxchat.data.attachments.transfer

import com.nyx.nyxchat.data.tor.OnionFixtures
import com.nyx.nyxchat.data.tor.OnionHosts
import com.nyx.nyxchat.data.tor.TorEngineException
import com.nyx.nyxchat.data.tor.TorNotRunningException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * [TorBlobTransfers] and [OnionBlobUrls] (`docs/protocols/attachments.md`): the blob bytes of a
 * whistle account go on a client that [TorHttp][com.nyx.nyxchat.data.tor.TorHttp] made, to the
 * onion host, with at most two transfers in flight, and only while the app is in the foreground.
 * The client here answers from an interceptor, so no socket is opened.
 */
class TorBlobTransfersTest {

    private companion object {
        const val HANDLE = "Zq3k_9LmNoPqRsTuVwXy12"
        const val TOKEN = "ls4mZPN6trddg7k7TcC_39Rly5d0VH5zWJ1BNJo8lEo"
        const val CT_SIZE = 200L
    }

    @get:Rule
    val folder = TemporaryFolder()

    private val target = BlobTarget.Relay(HANDLE, TOKEN)
    private val file: File by lazy { folder.newFile("object.nyxb").apply { writeBytes(ByteArray(CT_SIZE.toInt())) } }

    private val clientsBuilt = AtomicInteger()
    private val requests = CopyOnWriteArrayList<Request>()
    private val started = AtomicInteger()
    private val inFlight = AtomicInteger()
    private val maxInFlight = AtomicInteger()
    private var gate: CountDownLatch? = null
    private var failure: IOException? = null

    @Volatile
    private var foreground = true
    private val hostIndex = AtomicInteger()

    /** A client of the kind [com.nyx.nyxchat.data.tor.TorHttp] makes, with the network replaced by an answer of 200. */
    private fun newClient(): OkHttpClient {
        clientsBuilt.incrementAndGet()
        return OkHttpClient.Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                requests += request
                started.incrementAndGet()
                val now = inFlight.incrementAndGet()
                maxInFlight.accumulateAndGet(now) { a, b -> maxOf(a, b) }
                try {
                    gate?.await(10, TimeUnit.SECONDS)
                    failure?.let { throw it }
                    Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK").body("".toResponseBody()).build()
                } finally {
                    inFlight.decrementAndGet()
                }
            }
            .build()
    }

    @Volatile
    private var open = true

    private fun transfers(client: suspend () -> OkHttpClient = { newClient() }, hosts: OnionHosts = OnionFixtures.hosts) = TorBlobTransfers(
        newClient = client,
        urls = OnionBlobUrls(hosts, hostIndex),
        places = Semaphore(TorBlobTransfers.PLACES),
        foreground = { foreground },
        hostIndex = hostIndex,
        isOpen = { open },
    )

    // where the bytes go

    @Test
    fun `should PUT to the relay path on the onion host, on the client it built for the call`() = runBlocking {
        val result = transfers().put(target, CT_SIZE, file, 0, CT_SIZE)

        assertEquals(BlobPutResult.Complete, result)
        val request = requests.single()
        assertEquals("http", request.url.scheme)
        assertEquals(OnionFixtures.LIVE, request.url.host)
        assertEquals("/blob/v1/$HANDLE", request.url.encodedPath)
        assertEquals("Bearer $TOKEN", request.header("Authorization"))
        assertEquals(1, clientsBuilt.get())
    }

    @Test
    fun `should build a client for each call, so a call never reuses a port of another`() = runBlocking {
        val transfers = transfers()

        transfers.put(target, CT_SIZE, file, 0, CT_SIZE)
        transfers.queryUpload(target, CT_SIZE)

        assertEquals(2, clientsBuilt.get())
    }

    @Test
    fun `should send nothing when the build lists no onion host`() = runBlocking {
        val result = transfers(hosts = OnionHosts.NONE).put(target, CT_SIZE, file, 0, CT_SIZE)

        assertEquals(BlobPutResult.Failed(BlobHttpFailure.Refused), result)
        assertTrue(requests.isEmpty())
    }

    @Test
    fun `should fail a call as a network failure when Tor does not run, on no other route`() = runBlocking {
        val none = transfers(client = { throw TorNotRunningException() })
        val refused = transfers(client = { throw TorEngineException("too_many_ports") })

        assertEquals(BlobPutResult.Failed(BlobHttpFailure.Network), none.put(target, CT_SIZE, file, 0, CT_SIZE))
        assertEquals(BlobPutResult.Failed(BlobHttpFailure.Network), refused.queryUpload(target, CT_SIZE))
        assertTrue(requests.isEmpty())
    }

    @Test
    fun `should move to the next onion host after a network failure`() = runBlocking {
        val transfers = transfers()
        failure = IOException("down")

        val first = transfers.put(target, CT_SIZE, file, 0, CT_SIZE)
        failure = null
        val second = transfers.put(target, CT_SIZE, file, 0, CT_SIZE)

        assertEquals(BlobPutResult.Failed(BlobHttpFailure.Network), first)
        assertEquals(BlobPutResult.Complete, second)
        assertEquals(listOf(OnionFixtures.LIVE, OnionFixtures.SPARE), requests.map { it.url.host })
    }

    // at most two in flight

    @Test
    fun `should have no more than two transfers of an account in flight`() = runBlocking {
        gate = CountDownLatch(1)
        val transfers = transfers()

        val calls = (0 until 5).map { async(Dispatchers.IO) { transfers.put(target, CT_SIZE, file, 0, CT_SIZE) } }
        withTimeout(5_000) { while (started.get() < 2) delay(10) }
        // Time for a third to start, were it let to
        delay(300)
        assertEquals(2, started.get())

        gate!!.countDown()
        val results = withTimeout(10_000) { calls.awaitAll() }

        assertTrue(results.all { it == BlobPutResult.Complete })
        assertEquals(5, started.get())
        assertEquals(2, maxInFlight.get())
    }

    // the foreground only

    @Test
    fun `should send nothing, and build no client, while the app is in the background`() = runBlocking {
        foreground = false
        val transfers = transfers()

        assertEquals(BlobPutResult.Failed(BlobHttpFailure.Network), transfers.put(target, CT_SIZE, file, 0, CT_SIZE))
        assertEquals(BlobPutResult.Failed(BlobHttpFailure.Network), transfers.queryUpload(target, CT_SIZE))
        assertEquals(BlobGetResult.Failed(BlobHttpFailure.Network), transfers.get(target, "0m2JeFP9JgrI1NtrYYWwSg", CT_SIZE, 0, java.io.ByteArrayOutputStream()))
        assertEquals(0, clientsBuilt.get())
        assertTrue(requests.isEmpty())
    }

    @Test
    fun `should send nothing from a call that waited for a place and found the app hidden`() = runBlocking {
        gate = CountDownLatch(1)
        val transfers = transfers()
        val calls = (0 until 3).map { async(Dispatchers.IO) { transfers.put(target, CT_SIZE, file, 0, CT_SIZE) } }
        withTimeout(5_000) { while (started.get() < 2) delay(10) }

        // The app goes to the background while the third waits for a place
        foreground = false
        gate!!.countDown()
        val results = withTimeout(10_000) { calls.awaitAll() }

        assertEquals(2, results.count { it == BlobPutResult.Complete })
        assertEquals(1, results.count { it == BlobPutResult.Failed(BlobHttpFailure.Network) })
        assertEquals(2, requests.size)
    }

    // the whistle that is over

    @Test
    fun `should send nothing, and build no client, for a whistle that is closed, in the foreground or not`() = runBlocking {
        open = false
        val transfers = transfers()

        for (inForeground in listOf(true, false)) {
            foreground = inForeground
            assertEquals(BlobPutResult.Failed(BlobHttpFailure.Refused), transfers.put(target, CT_SIZE, file, 0, CT_SIZE))
            assertEquals(BlobPutResult.Failed(BlobHttpFailure.Refused), transfers.queryUpload(target, CT_SIZE))
            assertEquals(BlobGetResult.Failed(BlobHttpFailure.Refused), transfers.get(target, "0m2JeFP9JgrI1NtrYYWwSg", CT_SIZE, 0, java.io.ByteArrayOutputStream()))
        }
        assertEquals(0, clientsBuilt.get())
        assertTrue(requests.isEmpty())
        assertEquals(0, hostIndex.get())
    }

    @Test
    fun `should send nothing from a call that waited for a place and found the whistle closed`() = runBlocking {
        gate = CountDownLatch(1)
        val transfers = transfers()
        val calls = (0 until 3).map { async(Dispatchers.IO) { transfers.put(target, CT_SIZE, file, 0, CT_SIZE) } }
        withTimeout(5_000) { while (started.get() < 2) delay(10) }

        // The whistle is closed while the third waits for a place
        open = false
        gate!!.countDown()
        val results = withTimeout(10_000) { calls.awaitAll() }

        assertEquals(2, results.count { it == BlobPutResult.Complete })
        assertEquals(1, results.count { it == BlobPutResult.Failed(BlobHttpFailure.Refused) })
        assertEquals(2, requests.size)
        assertEquals(2, clientsBuilt.get())
    }

    // the url

    @Test
    fun `should name a relay object by its handle on the listed onion host, and refuse any other handle`() {
        val urls = OnionBlobUrls(OnionFixtures.hosts, AtomicInteger())

        assertEquals("http://${OnionFixtures.LIVE}/blob/v1/$HANDLE", urls.relayUrl(HANDLE).toString())
        assertNull(urls.relayUrl("short"))
        assertNull(urls.relayUrl("../../etc/passwd/xxxxxxx"))
        assertNull(urls.relayUrl("$HANDLE/extra"))
    }

    @Test
    fun `should follow the host index over the listed hosts, round and round`() {
        val index = AtomicInteger()
        val urls = OnionBlobUrls(OnionFixtures.hosts, index)

        val hosts = (0 until 3).map { urls.relayUrl(HANDLE)!!.host.also { index.incrementAndGet() } }

        assertEquals(listOf(OnionFixtures.LIVE, OnionFixtures.SPARE, OnionFixtures.LIVE), hosts)
    }

    @Test
    fun `should give no url when the build lists no host`() {
        assertNull(OnionBlobUrls(OnionHosts.NONE, AtomicInteger()).relayUrl(HANDLE))
    }
}

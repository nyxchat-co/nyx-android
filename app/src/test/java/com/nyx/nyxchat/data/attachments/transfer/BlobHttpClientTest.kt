package com.nyx.nyxchat.data.attachments.transfer

import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import com.nyx.nyxchat.data.network.interceptor.FixedUserAgentInterceptor
import com.nyx.nyxchat.data.network.interceptor.LoggingInterceptor
import com.nyx.nyxchat.data.network.security.CertificatePins
import com.nyx.nyxchat.data.network.security.ClearnetGate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.CertificatePinner
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.logging.HttpLoggingInterceptor
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.TimeUnit

/**
 * Tests for [BlobHttpClient] against a local HTTPS [MockWebServer] (`docs/protocols/attachments.md`, "Mediator control frames and transport"): the
 * shapes of the PUT, the status query and the GET; what it refuses before a byte leaves (a host
 * outside the list, a handle that breaks its pattern, a host without a pin); a certificate that
 * matches no pin; redirects, which are never followed; the size cut-off; timeouts; and how its own
 * [OkHttpClient] is built. The relay is the only transport.
 *
 * The server presents a certificate made for this run ([TestTls]); the client trusts it, and pins
 * it unless a test says otherwise. The server's origin stands in for the mediator origin.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class BlobHttpClientTest {

    private companion object {
        const val BLOB = "0m2JeFP9JgrI1NtrYYWwSg"
        const val HANDLE = "Zq3k_9LmNoPqRsTuVwXy12"
        const val TOKEN = "ls4mZPN6trddg7k7TcC_39Rly5d0VH5zWJ1BNJo8lEo"
        const val CT_SIZE = 200L
        const val SHORT_TIMEOUT_MS = 300L
        const val RELAY_RANGE = 8L * 1024 * 1024
    }

    @get:Rule
    val folder = TemporaryFolder()

    private val tls = TestTls.localhost()
    private val server = MockWebServer()
    private val other = MockWebServer()
    private lateinit var origin: String
    private lateinit var policy: BlobUrlPolicy
    private lateinit var client: BlobHttpClient

    private val bytes = ByteArray(CT_SIZE.toInt()) { (it * 7 + 3).toByte() }
    private lateinit var file: File

    @Before
    fun setUp() {
        // HTTP/1.1 only: a chunked body means transfer-encoding chunks here. Over h2, which the
        // JDK negotiates on some hosts, MockWebServer sends the chunk framing as body bytes.
        server.protocols = listOf(Protocol.HTTP_1_1)
        server.useHttps(tls.serverSocketFactory)
        server.start()
        other.protocols = listOf(Protocol.HTTP_1_1)
        other.useHttps(tls.serverSocketFactory)
        other.start()
        origin = server.url("/").toString().trimEnd('/')
        policy = BlobUrlPolicy(mediatorOrigin = origin)
        client = clientWith(pins(tls.pin))
        file = folder.newFile("object.nyxb").apply { writeBytes(bytes) }
        ShadowLog.clear()
    }

    @After
    fun tearDown() {
        server.close()
        other.close()
    }

    private fun pins(vararg pin: String, enforced: Boolean = true) = BlobHttpClientFactory.BlobPins(
        CertificatePinner.Builder().apply { if (pin.isNotEmpty()) add(server.hostName, *pin) }.build(),
        enforced,
    )

    private fun clientWith(
        pins: BlobHttpClientFactory.BlobPins,
        policy: BlobUrlPolicy = this.policy,
        builder: OkHttpClient.Builder = OkHttpClient.Builder(),
        timeoutMs: Long = 5_000,
    ) = BlobHttpClient(
        BlobHttpClientFactory.create(
            policy = policy,
            pins = pins,
            gate = ClearnetGate { false },
            builder = builder.sslSocketFactory(tls.clientSocketFactory, tls.trustManager),
            connectTimeoutMs = timeoutMs,
            readTimeoutMs = timeoutMs,
            writeTimeoutMs = timeoutMs,
        ),
        policy,
    )

    private val relay = BlobTarget.Relay(HANDLE, TOKEN)

    private fun respond(code: Int, configure: MockResponse.Builder.() -> Unit = {}) = server.enqueue(MockResponse.Builder().code(code).apply(configure).build())

    private fun slice(range: IntRange = bytes.indices) = Buffer().write(bytes.copyOfRange(range.first, range.last + 1))

    private fun take() = requireNotNull(server.takeRequest(5, TimeUnit.SECONDS)) { "no request reached the server" }

    // uploads

    @Test
    fun `should PUT a whole object to the relay with its Content-Range, bearer token and no cookie`() = runBlocking {
        respond(201)

        val result = client.put(relay, CT_SIZE, file, offset = 0, length = CT_SIZE)

        assertEquals(BlobPutResult.Complete, result)
        val request = take()
        assertEquals("PUT", request.method)
        assertEquals("/blob/v1/$HANDLE", request.url.encodedPath)
        assertEquals("bytes 0-199/200", request.headers["Content-Range"])
        assertEquals("200", request.headers["Content-Length"])
        assertEquals("application/octet-stream", request.headers["Content-Type"])
        assertEquals("Bearer $TOKEN", request.headers["Authorization"])
        assertNull(request.headers["Cookie"])
        assertEquals("identity", request.headers["Accept-Encoding"])
        assertArrayEquals(bytes, request.body?.toByteArray())
    }

    @Test
    fun `should PUT a chunk to the relay with its bearer token in a header and the octet-stream type`() = runBlocking {
        respond(308) { addHeader("Range", "bytes=0-149") }

        val result = client.put(relay, CT_SIZE, file, offset = 100, length = 50)

        assertEquals(BlobPutResult.Incomplete(150), result)
        val request = take()
        assertEquals("/blob/v1/$HANDLE", request.url.encodedPath)
        assertNull(request.url.query)
        assertEquals("Bearer $TOKEN", request.headers["Authorization"])
        assertEquals("application/octet-stream", request.headers["Content-Type"])
        assertEquals("bytes 100-149/200", request.headers["Content-Range"])
        assertArrayEquals(bytes.copyOfRange(100, 150), request.body?.toByteArray())
    }

    @Test
    fun `should ask for the stored offset with an empty PUT`() = runBlocking {
        respond(308) { addHeader("Range", "bytes=0-99") }
        respond(308)
        respond(200)

        assertEquals(BlobPutResult.Incomplete(100), client.queryUpload(relay, CT_SIZE))
        assertEquals(BlobPutResult.Incomplete(0), client.queryUpload(relay, CT_SIZE))
        assertEquals(BlobPutResult.Complete, client.queryUpload(relay, CT_SIZE))

        val first = take()
        assertEquals("PUT", first.method)
        assertEquals("bytes */200", first.headers["Content-Range"])
        assertEquals(0L, first.bodySize)
        assertEquals("Bearer $TOKEN", take().headers["Authorization"])
    }

    @Test
    fun `should read a 308 whose Range it cannot use as malformed`() = runBlocking {
        listOf("bytes=5-99", "bytes=0-200", "bytes=0-", "bytes 0-99", "items=0-99", "bytes=0-99,120-130").forEach { range ->
            respond(308) { addHeader("Range", range) }

            assertEquals(range, BlobPutResult.Failed(BlobHttpFailure.Malformed), client.queryUpload(relay, CT_SIZE))
        }
    }

    @Test
    fun `should hand back an error status with its Retry-After in whole seconds`() = runBlocking {
        respond(429) { addHeader("Retry-After", "7") }
        respond(503) { addHeader("Retry-After", "Wed, 21 Oct 2026 07:28:00 GMT") }
        respond(410)
        respond(401)

        assertEquals(BlobPutResult.Failed(BlobHttpFailure.Status(429, 7)), client.put(relay, CT_SIZE, file, 0, CT_SIZE))
        assertEquals(BlobPutResult.Failed(BlobHttpFailure.Status(503, null)), client.put(relay, CT_SIZE, file, 0, CT_SIZE))
        assertEquals(BlobPutResult.Failed(BlobHttpFailure.Status(410, null)), client.queryUpload(relay, CT_SIZE))
        assertEquals(BlobGetResult.Failed(BlobHttpFailure.Status(401, null)), client.get(relay, BLOB, CT_SIZE, 0, ByteArrayOutputStream()))
    }

    @Test
    fun `should send nothing for a range outside the object, and read a short local file as a local failure`() = runBlocking {
        listOf(0L to 0L, -1L to 10L, 150L to 51L, 0L to 201L).forEach { (offset, length) ->
            assertEquals(BlobPutResult.Failed(BlobHttpFailure.BadRequest), client.put(relay, CT_SIZE, file, offset, length))
        }
        assertEquals(BlobPutResult.Failed(BlobHttpFailure.BadRequest), client.put(relay, 87, file, 0, 50))
        assertEquals(BlobGetResult.Failed(BlobHttpFailure.BadRequest), client.get(relay, BLOB, CT_SIZE, CT_SIZE, ByteArrayOutputStream()))
        file.writeBytes(bytes.copyOf(100))
        assertEquals(BlobPutResult.Failed(BlobHttpFailure.LocalIo), client.put(relay, CT_SIZE, file, 50, 100))

        assertEquals(0, server.requestCount)
    }

    // downloads

    @Test
    fun `should GET a whole object without a Range and write it to the sink`() = runBlocking {
        respond(200) { body(slice()) }
        val sink = ByteArrayOutputStream()

        val result = client.get(relay, BLOB, CT_SIZE, offset = 0, sink = sink)

        assertEquals(BlobGetResult.Received(CT_SIZE), result)
        assertArrayEquals(bytes, sink.toByteArray())
        val request = take()
        assertEquals("GET", request.method)
        assertEquals("/blob/v1/$HANDLE", request.url.encodedPath)
        assertNull(request.headers["Range"])
        assertEquals("Bearer $TOKEN", request.headers["Authorization"])
        assertEquals("identity", request.headers["Accept-Encoding"])
    }

    @Test
    fun `should resume a download with a Range to the end and take the 206 that starts there`() = runBlocking {
        respond(206) {
            addHeader("Content-Range", "bytes 50-199/200")
            body(slice(50 until 200))
        }
        val sink = ByteArrayOutputStream()

        val result = client.get(relay, BLOB, CT_SIZE, offset = 50, sink = sink)

        assertEquals(BlobGetResult.Received(150), result)
        assertArrayEquals(bytes.copyOfRange(50, 200), sink.toByteArray())
        assertEquals("bytes=50-199", take().headers["Range"])
    }

    @Test
    fun `should ask the relay for at most 8 MiB from an offset, with its token`() = runBlocking {
        val large = 20L * 1024 * 1024
        respond(416)

        val result = client.get(relay, BLOB, large, offset = 1, sink = ByteArrayOutputStream())

        assertEquals(BlobGetResult.Failed(BlobHttpFailure.Status(416, null)), result)
        val request = take()
        assertEquals("/blob/v1/$HANDLE", request.url.encodedPath)
        assertEquals("bytes=1-$RELAY_RANGE", request.headers["Range"])
        assertEquals("Bearer $TOKEN", request.headers["Authorization"])
    }

    @Test
    fun `should read a 200 to a ranged GET, a 206 to a whole one and a Content-Range that does not fit as malformed`() = runBlocking {
        respond(200) { body(slice()) }
        assertEquals(BlobGetResult.Failed(BlobHttpFailure.Malformed), client.get(relay, BLOB, CT_SIZE, 50, ByteArrayOutputStream()))

        respond(206) {
            addHeader("Content-Range", "bytes 0-199/200")
            body(slice())
        }
        assertEquals(BlobGetResult.Failed(BlobHttpFailure.Malformed), client.get(relay, BLOB, CT_SIZE, 0, ByteArrayOutputStream()))

        listOf("bytes 40-199/200", "bytes 50-199/300", "bytes 50-199/*", "bytes 50-210/200", "bytes 50-49/200", "").forEach { contentRange ->
            respond(206) {
                if (contentRange.isNotEmpty()) addHeader("Content-Range", contentRange)
                body(slice(50 until 200))
            }
            val sink = ByteArrayOutputStream()
            assertEquals(contentRange, BlobGetResult.Failed(BlobHttpFailure.Malformed), client.get(relay, BLOB, CT_SIZE, 50, sink))
            assertEquals(0, sink.size())
        }
    }

    @Test
    fun `should hand back what a shorter body carried`() = runBlocking {
        respond(200) { body(slice(0 until 120)) }
        val sink = ByteArrayOutputStream()

        assertEquals(BlobGetResult.Received(120), client.get(relay, BLOB, CT_SIZE, 0, sink))
        assertEquals(120, sink.size())
    }

    // the size cut-off

    @Test
    fun `should refuse a body whose Content-Length is over the granted size before reading it`() = runBlocking {
        respond(200) { body(Buffer().write(ByteArray(CT_SIZE.toInt() + 100))) }
        val sink = ByteArrayOutputStream()

        assertEquals(BlobGetResult.Failed(BlobHttpFailure.TooLarge), client.get(relay, BLOB, CT_SIZE, 0, sink))
        assertEquals(0, sink.size())
    }

    @Test
    fun `should cut off a chunked body the moment it passes the granted size`() = runBlocking {
        respond(200) { chunkedBody(Buffer().write(bytes).write(ByteArray(64 * 1024)), 1_000) }
        val sink = ByteArrayOutputStream()

        assertEquals(BlobGetResult.Failed(BlobHttpFailure.TooLarge), client.get(relay, BLOB, CT_SIZE, 0, sink))
        assertArrayEquals(bytes, sink.toByteArray())
    }

    @Test
    fun `should cut off a ranged body that passes its Content-Range`() = runBlocking {
        respond(206) {
            addHeader("Content-Range", "bytes 50-99/200")
            chunkedBody(slice(50 until 200), 16)
        }
        val sink = ByteArrayOutputStream()

        assertEquals(BlobGetResult.Failed(BlobHttpFailure.TooLarge), client.get(relay, BLOB, CT_SIZE, 50, sink))
        assertEquals(50, sink.size())
    }

    @Test
    fun `should report a sink that cannot be written as a local failure`() = runBlocking {
        respond(200) { body(slice()) }
        val broken = object : OutputStream() {
            override fun write(b: Int) = throw IOException("disk full")
        }

        assertEquals(BlobGetResult.Failed(BlobHttpFailure.LocalIo), client.get(relay, BLOB, CT_SIZE, 0, broken))
    }

    // what never leaves the app

    @Test
    fun `should send nothing to a Google storage host, plain http or another host`() = runBlocking {
        listOf(
            "https://storage.googleapis.com/upload/storage/v1/b/nyx-blobs/o?uploadType=resumable&upload_id=ABPtcPoAx1",
            "https://storage.googleapis.com/nyx-blobs/b/$BLOB?X-Goog-Algorithm=GOOG4-RSA-SHA256",
            origin.replace("https://", "http://") + "/blob/v1/$HANDLE",
            other.url("/blob/v1/$HANDLE").toString(),
        ).forEach { url ->
            val failure = runCatching { client.okHttpClient.newCall(Request.Builder().url(url).build()).execute() }.exceptionOrNull()
            assertTrue("$url: expected a refusal, got $failure", failure is BlobHostRefusedException)
        }

        assertEquals(0, server.requestCount)
        assertEquals(0, other.requestCount)
    }

    @Test
    fun `should have no Google storage transport left`() {
        assertEquals(listOf("RELAY"), BlobTransport.entries.map { it.name })
        assertEquals(listOf("Relay"), BlobTarget::class.sealedSubclasses.map { it.simpleName })
    }

    @Test
    fun `should refuse in the client itself a request to a host outside the allowlist, before connecting`() {
        val request = Request.Builder().url(other.url("/upload/storage/v1/b/x/o")).build()

        val failure = runCatching { client.okHttpClient.newCall(request).execute() }.exceptionOrNull()

        assertTrue("expected a refusal, got $failure", failure is BlobHostRefusedException)
        assertEquals(BlobHostRefusedException.Reason.NOT_ALLOWED, (failure as BlobHostRefusedException).reason)
        assertEquals(0, other.requestCount)
        assertFalse(failure.message.orEmpty().contains(other.hostName + ":" + other.port))
    }

    @Test
    fun `should send nothing for a relay handle or token that breaks its pattern`() = runBlocking {
        listOf(
            BlobTarget.Relay("short", TOKEN),
            BlobTarget.Relay("Zq3k/9LmNoPqRsTuVwXy12", TOKEN),
            BlobTarget.Relay("..%2Forgs%2F_evil_xyzab", TOKEN),
            BlobTarget.Relay(HANDLE, "short"),
            BlobTarget.Relay(HANDLE, "${TOKEN.dropLast(2)}\r\n"),
        ).forEach { target ->
            assertEquals(BlobPutResult.Failed(BlobHttpFailure.Refused), client.put(target, CT_SIZE, file, 0, CT_SIZE))
            assertEquals(BlobGetResult.Failed(BlobHttpFailure.Refused), client.get(target, BLOB, CT_SIZE, 0, ByteArrayOutputStream()))
        }

        assertEquals(0, server.requestCount)
    }

    @Test
    fun `should send nothing to the relay without an HTTPS mediator origin`() = runBlocking {
        listOf(null, origin.replace("https://", "http://")).forEach { mediator ->
            val noRelay = BlobUrlPolicy(mediatorOrigin = mediator)

            val result = clientWith(pins(tls.pin), noRelay).put(relay, CT_SIZE, file, 0, CT_SIZE)

            assertEquals(BlobPutResult.Failed(BlobHttpFailure.Refused), result)
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `should send nothing to a host whose certificate matches no pin`() = runBlocking {
        // The production mediator set, pinned for the local host: the chain is trusted but not pinned
        val isrg = CertificatePins.MEDIATOR_CONFIG.allPins().toTypedArray()
        val wrongPin = clientWith(pins(*isrg))

        assertEquals(BlobPutResult.Failed(BlobHttpFailure.Tls), wrongPin.put(relay, CT_SIZE, file, 0, CT_SIZE))
        assertEquals(BlobGetResult.Failed(BlobHttpFailure.Tls), wrongPin.get(relay, BLOB, CT_SIZE, 0, ByteArrayOutputStream()))

        assertEquals(0, server.requestCount)
    }

    @Test
    fun `should send nothing to a host without a pin where pins are enforced, and go on where they are not`() = runBlocking {
        assertEquals(BlobPutResult.Failed(BlobHttpFailure.Refused), clientWith(pins()).queryUpload(relay, CT_SIZE))
        assertEquals(0, server.requestCount)

        respond(308)
        assertEquals(BlobPutResult.Incomplete(0), clientWith(pins(enforced = false)).queryUpload(relay, CT_SIZE))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `should follow no redirect`() = runBlocking {
        respond(302) { addHeader("Location", "$origin/blob/v1/$HANDLE?elsewhere") }
        respond(301) { addHeader("Location", "$origin/blob/v1/$HANDLE") }
        respond(307) { addHeader("Location", other.url("/blob/v1/$HANDLE").toString()) }

        assertEquals(BlobPutResult.Failed(BlobHttpFailure.Status(302, null)), client.put(relay, CT_SIZE, file, 0, CT_SIZE))
        assertEquals(BlobGetResult.Failed(BlobHttpFailure.Status(301, null)), client.get(relay, BLOB, CT_SIZE, 0, ByteArrayOutputStream()))
        assertEquals(BlobGetResult.Failed(BlobHttpFailure.Status(307, null)), client.get(relay, BLOB, CT_SIZE, 0, ByteArrayOutputStream()))

        assertEquals(3, server.requestCount)
        assertEquals(0, other.requestCount)
    }

    // timeouts and cancellation

    @Test
    fun `should time out a response that does not start`() = runBlocking {
        respond(200) {
            headersDelay(2, TimeUnit.SECONDS)
            body(slice())
        }

        val result = clientWith(pins(tls.pin), timeoutMs = SHORT_TIMEOUT_MS).get(relay, BLOB, CT_SIZE, 0, ByteArrayOutputStream())

        assertEquals(BlobGetResult.Failed(BlobHttpFailure.Timeout), result)
    }

    @Test
    fun `should time out a body that stalls`() = runBlocking {
        respond(200) {
            body(slice())
            throttleBody(50, 2, TimeUnit.SECONDS)
        }

        val result = clientWith(pins(tls.pin), timeoutMs = SHORT_TIMEOUT_MS).get(relay, BLOB, CT_SIZE, 0, ByteArrayOutputStream())

        assertEquals(BlobGetResult.Failed(BlobHttpFailure.Timeout), result)
    }

    @Test
    fun `should hand a cancelled caller its cancellation and end the call`() = runBlocking {
        respond(200) {
            headersDelay(10, TimeUnit.SECONDS)
            body(slice())
        }

        val call = async(Dispatchers.Default) { client.get(relay, BLOB, CT_SIZE, 0, ByteArrayOutputStream()) }
        delay(200)
        call.cancel()

        val failure = withTimeout(2_000) { runCatching { call.await() }.exceptionOrNull() }
        assertTrue("expected a cancellation, got $failure", failure is CancellationException)
    }

    @Test
    fun `cancelling in flight closes the idle connection, so nothing stays open to the clearnet host`() = runBlocking {
        respond(201)
        client.put(relay, CT_SIZE, file, offset = 0, length = CT_SIZE)
        take()
        assertEquals("the connection is kept for the next call", 1, client.okHttpClient.connectionPool.connectionCount())

        client.cancelInFlight()

        assertEquals(0, client.okHttpClient.connectionPool.connectionCount())
    }

    // how the client is built

    @Test
    fun `should build its own client with no logging interceptor, no redirects, no cookies, no cache and explicit timeouts`() {
        val built = BlobHttpClient(BlobUrlPolicy(MediatorOriginConfig("https://mediator.nyxchat.co")), ClearnetGate { false }).okHttpClient

        assertEquals(listOf(ClearnetGate::class, BlobHostGuard::class, FixedUserAgentInterceptor::class), built.interceptors.map { it::class })
        assertTrue(built.networkInterceptors.isEmpty())
        assertFalse(built.followRedirects)
        assertFalse(built.followSslRedirects)
        assertFalse(built.retryOnConnectionFailure)
        assertEquals(CookieJar.NO_COOKIES, built.cookieJar)
        assertNull(built.cache)
        assertEquals(BlobHttpClientFactory.CONNECT_TIMEOUT_MS.toInt(), built.connectTimeoutMillis)
        assertEquals(BlobHttpClientFactory.READ_TIMEOUT_MS.toInt(), built.readTimeoutMillis)
        assertEquals(BlobHttpClientFactory.WRITE_TIMEOUT_MS.toInt(), built.writeTimeoutMillis)
        assertEquals(0, built.callTimeoutMillis)
    }

    @Test
    fun `should pin the client the app builds to the mediator's set in a release build, and to nothing in a debug one`() {
        val built = BlobHttpClient(BlobUrlPolicy(MediatorOriginConfig("https://mediator.nyxchat.co")), ClearnetGate { false }).okHttpClient
        assertTrue(CertificatePins.MEDIATOR_CONFIG.allPins().isNotEmpty())

        val expected = if (BuildConfig.DEBUG) emptySet() else CertificatePins.MEDIATOR_CONFIG.allPins().toSet()
        assertEquals(expected, built.certificatePinner.findMatchingPins("mediator.nyxchat.co").map { it.toString() }.toSet())
    }

    @Test
    fun `should refuse in the client the app builds an allowed host without a pin in a release build, before connecting`() = runBlocking {
        // The local server is the mediator origin, and no pin names it. A release build refuses it
        // before a connection opens; a debug build lets the request on to TLS, where the system
        // trust store, which does not hold the test certificate, ends it
        val built = BlobHttpClient(BlobUrlPolicy(mediatorOrigin = origin), ClearnetGate { false })

        val result = built.queryUpload(relay, CT_SIZE)

        assertEquals(BlobPutResult.Failed(if (BuildConfig.DEBUG) BlobHttpFailure.Tls else BlobHttpFailure.Refused), result)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `should drop every interceptor the builder it is given carries`() {
        val builder = OkHttpClient.Builder()
            .addInterceptor(LoggingInterceptor())
            .addInterceptor(HttpLoggingInterceptor().setLevel(HttpLoggingInterceptor.Level.BODY))
            .addNetworkInterceptor(HttpLoggingInterceptor())

        val built = BlobHttpClientFactory.create(policy, pins(tls.pin), ClearnetGate { false }, builder)

        assertEquals(listOf(ClearnetGate::class, BlobHostGuard::class, FixedUserAgentInterceptor::class), built.interceptors.map { it::class })
        assertTrue(built.networkInterceptors.isEmpty())
    }

    @Test
    fun `should pin the mediator to the ISRG roots in a release build, and nothing else`() {
        val pins = BlobHttpClientFactory.pins(debug = false)
        val isrg = CertificatePins.MEDIATOR_CONFIG.allPins().toSet()

        assertTrue(pins.enforced)
        assertEquals(4, isrg.size)
        assertEquals(isrg, pins.pinner.findMatchingPins("mediator.nyxchat.co").map { it.toString() }.toSet())
        listOf(
            "storage.googleapis.com",
            "www.googleapis.com",
            "evil.example",
            "a.mediator.nyxchat.co",
            "navia-abc.example.net",
        ).forEach { host ->
            assertTrue(host, pins.pinner.findMatchingPins(host).isEmpty())
        }
    }

    @Test
    fun `should enforce pins in a debug build only for hosts that ask for it, as the app client does`() {
        val pins = BlobHttpClientFactory.pins(debug = true)

        assertFalse(pins.enforced)
        assertTrue(pins.pinner.findMatchingPins("mediator.nyxchat.co").isEmpty())
        assertEquals(!BuildConfig.DEBUG, BlobHttpClientFactory.pins(BuildConfig.DEBUG).enforced)
    }

    // what reaches a log or a string

    @Test
    fun `should write nothing to the log and carry no URL, handle or token in a target or a result`() = runBlocking {
        respond(308) { addHeader("Range", "bytes=0-99") }
        respond(429) { addHeader("Retry-After", "3") }
        val results = listOf(
            client.queryUpload(relay, CT_SIZE),
            client.put(relay, CT_SIZE, file, 0, CT_SIZE),
            client.get(BlobTarget.Relay("bad", TOKEN), BLOB, CT_SIZE, 0, ByteArrayOutputStream()),
        )

        assertTrue(ShadowLog.getLogs().none { it.tag.startsWith("Blob") || HANDLE in it.msg || TOKEN in it.msg })
        val strings = results.map { it.toString() } + listOf(relay.toString())
        strings.forEach { text ->
            listOf(HANDLE, TOKEN, BLOB, "upload_id", server.hostName + ":" + server.port).forEach { secret ->
                assertFalse("$secret in $text", text.contains(secret))
            }
        }
    }
}

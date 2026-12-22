package com.nyx.nyxchat.data.directory

import coil3.ImageLoader
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.data.attachments.crypto.TestJpeg
import com.nyx.nyxchat.data.attachments.transfer.TestTls
import com.nyx.nyxchat.domain.model.OrgLogoRef
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * [OrgLogoFetcher], the one way an organisation logo is fetched: https at the mediator origin only,
 * no redirect, at most 256 KiB, JPEG or PNG only. The server is a local HTTPS server standing in
 * for the mediator origin.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class OrgLogoFetcherTest {

    private val tls = TestTls.localhost()
    private val server = MockWebServer()
    private val other = MockWebServer()
    private lateinit var origin: String
    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0x0D) + "IHDR".toByteArray() + ByteArray(64)
    private val jpeg = TestJpeg.header(64, 64)

    @Before
    fun setUp() {
        listOf(server, other).forEach {
            it.protocols = listOf(Protocol.HTTP_1_1)
            it.useHttps(tls.serverSocketFactory)
            it.start()
        }
        origin = server.url("/").toString().trimEnd('/')
    }

    @After
    fun tearDown() {
        server.close()
        other.close()
    }

    private fun fetch(url: String): Result<SourceFetchResult> = runCatching {
        runBlocking {
            OrgLogoFetcher(fetcherTransport(), MediatorOriginConfig(origin), Dispatchers.IO)
                .create(OrgLogoRef(url), Options(RuntimeEnvironment.getApplication()), mock<ImageLoader>())!!.fetch() as SourceFetchResult
        }
    }

    private fun fetcherTransport() = dagger.Lazy<DirectoryTransport> {
        LocalDirectoryTransport(origin, OkHttpClient.Builder().sslSocketFactory(tls.clientSocketFactory, tls.trustManager).build())
    }

    private fun reason(result: Result<*>) = (result.exceptionOrNull() as? OrgLogoException)?.reason

    @Test
    fun `should fetch a PNG logo from the mediator origin`() {
        server.enqueue(MockResponse.Builder().code(200).body(Buffer().write(png)).build())

        val result = fetch("$origin/orgs/acme/logo")

        assertTrue(result.exceptionOrNull().toString(), result.isSuccess)
        assertEquals("image/png", result.getOrThrow().mimeType)
        assertArrayEquals(png, result.getOrThrow().source.source().readByteArray())
        assertEquals("/orgs/acme/logo", server.takeRequest().url.encodedPath)
    }

    @Test
    fun `should fetch a JPEG logo`() {
        server.enqueue(MockResponse.Builder().code(200).body(Buffer().write(jpeg)).build())

        assertEquals("image/jpeg", fetch("$origin/l").getOrThrow().mimeType)
    }

    @Test
    fun `should remember a missing logo for the life of the fetcher and retry any other failure`() {
        listOf("/missing" to 404, "/broken" to 500).forEach { (path, code) ->
            repeat(if (code == 404) 1 else 2) { server.enqueue(MockResponse.Builder().code(code).build()) }
            val fetcher = OrgLogoFetcher(fetcherTransport(), MediatorOriginConfig(origin), Dispatchers.IO)
            val before = server.requestCount

            repeat(2) { runCatching { runBlocking { fetcher.create(OrgLogoRef("$origin$path"), Options(RuntimeEnvironment.getApplication()), mock<ImageLoader>())!!.fetch() } } }

            assertEquals(path, if (code == 404) 1 else 2, server.requestCount - before)
        }
    }

    @Test
    fun `should ask again for a missing logo once the misses are forgotten`() {
        val misses = OrgLogoMisses()
        val fetcher = OrgLogoFetcher(fetcherTransport(), MediatorOriginConfig(origin), Dispatchers.IO, misses)
        repeat(2) { server.enqueue(MockResponse.Builder().code(404).build()) }
        val before = server.requestCount

        listOf(false, false, true, false).forEach { forget ->
            if (forget) misses.clear()
            runCatching { runBlocking { fetcher.create(OrgLogoRef("$origin/gone"), Options(RuntimeEnvironment.getApplication()), mock<ImageLoader>())!!.fetch() } }
        }

        assertEquals(2, server.requestCount - before)
    }

    @Test
    fun `should refuse a URL on another host before any connection`() {
        val result = fetch(other.url("/logo").toString())

        assertEquals(OrgLogoException.Reason.REFUSED, reason(result))
        assertEquals(0, other.requestCount)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `should refuse plain http, even on the mediator host`() {
        val result = fetch(origin.replace("https://", "http://") + "/logo")

        assertEquals(OrgLogoException.Reason.REFUSED, reason(result))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `should refuse every URL when the build resolved no mediator origin`() {
        val result = runCatching {
            runBlocking {
                OrgLogoFetcher(fetcherTransport(), MediatorOriginConfig(null), Dispatchers.IO)
                    .create(OrgLogoRef("$origin/logo"), Options(RuntimeEnvironment.getApplication()), mock<ImageLoader>())!!.fetch()
            }
        }

        assertEquals(OrgLogoException.Reason.REFUSED, reason(result))
    }

    @Test
    fun `should not follow a redirect, not even to another host`() {
        server.enqueue(MockResponse.Builder().code(302).addHeader("Location", other.url("/logo").toString()).build())

        val result = fetch("$origin/logo")

        assertEquals(OrgLogoException.Reason.STATUS, reason(result))
        assertEquals("the redirect target was never asked", 0, other.requestCount)
    }

    @Test
    fun `should refuse a logo whose Content-Length is over 256 KiB`() {
        server.enqueue(MockResponse.Builder().code(200).body(Buffer().write(png + ByteArray(OrgLogoFetcher.MAX_BYTES.toInt()))).build())

        assertEquals(OrgLogoException.Reason.TOO_LARGE, reason(fetch("$origin/logo")))
    }

    @Test
    fun `should cut off a chunked logo that passes 256 KiB`() {
        server.enqueue(MockResponse.Builder().code(200).chunkedBody(Buffer().write(png + ByteArray(OrgLogoFetcher.MAX_BYTES.toInt())), 4_096).build())

        assertEquals(OrgLogoException.Reason.TOO_LARGE, reason(fetch("$origin/logo")))
    }

    @Test
    fun `should take a logo of exactly 256 KiB`() {
        val exact = png + ByteArray(OrgLogoFetcher.MAX_BYTES.toInt() - png.size)
        server.enqueue(MockResponse.Builder().code(200).body(Buffer().write(exact)).build())

        assertEquals(OrgLogoFetcher.MAX_BYTES, fetch("$origin/logo").getOrThrow().source.source().readByteArray().size.toLong())
    }

    @Test
    fun `should refuse anything but JPEG and PNG whatever its Content-Type says`() {
        listOf(
            "<svg xmlns='http://www.w3.org/2000/svg'/>".toByteArray(),
            "GIF89a".toByteArray() + ByteArray(32),
            "RIFF\u0000\u0000\u0000\u0000WEBPVP8 ".toByteArray() + ByteArray(32),
            "<html><script>alert(1)</script></html>".toByteArray(),
            ByteArray(64),
        ).forEach { body ->
            server.enqueue(MockResponse.Builder().code(200).addHeader("Content-Type", "image/png").body(Buffer().write(body)).build())

            assertEquals(OrgLogoException.Reason.FORMAT, reason(fetch("$origin/logo")))
        }
    }

    @Test
    fun `should refuse an error status`() {
        server.enqueue(MockResponse.Builder().code(404).build())

        assertEquals(OrgLogoException.Reason.STATUS, reason(fetch("$origin/logo")))
    }

    @Test
    fun `should name no URL in its failure, which can reach a log`() {
        val failure = fetch(other.url("/secret-path").toString()).exceptionOrNull()

        assertNotNull(failure)
        assertFalse(failure!!.message.orEmpty().contains("secret-path"))
    }

    @Test
    fun `should key a logo in the memory cache by its URL, nothing on disk`() {
        assertEquals("nyx-org-logo:https://h/x", OrgLogoKeyer.key(OrgLogoRef("https://h/x"), Options(RuntimeEnvironment.getApplication())))
    }
}

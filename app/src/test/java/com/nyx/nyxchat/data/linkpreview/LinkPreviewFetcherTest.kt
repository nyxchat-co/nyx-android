package com.nyx.nyxchat.data.linkpreview

import com.nyx.nyxchat.data.attachments.decode.DecodeFailure
import com.nyx.nyxchat.data.attachments.decode.DecodeResult
import com.nyx.nyxchat.data.attachments.decode.ImageFormat
import com.nyx.nyxchat.data.attachments.transfer.TestTls
import com.nyx.nyxchat.data.network.security.ClearnetGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress

/** The fetcher against a local HTTPS server: what it follows, what it refuses and where it stops reading. */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class LinkPreviewFetcherTest {

    private val tls = TestTls.localhost()
    private val server = MockWebServer()
    private var thumbInputs = 0
    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 9, 9, 9)

    private lateinit var fetcher: LinkPreviewFetcher
    private lateinit var okHttp: OkHttpClient

    @Before
    fun setUp() {
        server.protocols = listOf(Protocol.HTTP_1_1)
        server.useHttps(tls.serverSocketFactory)
        server.start()
        okHttp = LinkPreviewFetcher.newClient(
            gate = ClearnetGate { false },
            dns = Dns { listOf(InetAddress.getLoopbackAddress()) },
            builder = OkHttpClient.Builder().sslSocketFactory(tls.clientSocketFactory, tls.trustManager),
        )
        fetcher = LinkPreviewFetcher(
            client = okHttp,
            policy = LinkUrlPolicy(port = server.port, allowSingleLabelHost = true),
            makeThumb = {
                thumbInputs++
                jpeg
            },
            ioDispatcher = Dispatchers.IO,
        )
    }

    @After
    fun tearDown() = server.close()

    private fun url(path: String = "/") = "https://localhost:${server.port}$path"

    private fun html(body: String, type: String = "text/html; charset=utf-8") = MockResponse.Builder().code(200).addHeader("Content-Type", type).body(body).build()

    private fun redirect(to: String) = MockResponse.Builder().code(302).addHeader("Location", to).build()

    private fun fetch(path: String = "/") = runBlocking { fetcher.fetch(url(path)) }

    @Test
    fun `builds a preview from the og tags and takes the picture`() {
        server.enqueue(html("""<head><meta property="og:title" content="Hello"><meta property="og:description" content="World"><meta property="og:image" content="${url("/i.png")}"></head>"""))
        server.enqueue(MockResponse.Builder().code(200).addHeader("Content-Type", "image/png").body(Buffer().write(jpeg)).build())

        val preview = fetch()

        assertEquals("Hello", preview?.title)
        assertEquals("World", preview?.description)
        assertEquals(url(), preview?.url)
        assertEquals(1, thumbInputs)
        assertTrue(preview?.thumb?.contentEquals(jpeg) == true)
    }

    @Test
    fun `cancelling in flight closes the idle connection, so nothing stays open to the page host`() {
        server.enqueue(html("<title>T</title>"))
        fetch()
        assertEquals("the connection is kept for the next fetch", 1, okHttp.connectionPool.connectionCount())

        fetcher.cancelInFlight()

        assertEquals(0, okHttp.connectionPool.connectionCount())
    }

    @Test
    fun `sends no cookies, referer or credentials`() {
        server.enqueue(html("<title>T</title>"))

        fetch()

        val request = server.takeRequest()
        assertNull(request.headers["Referer"])
        assertNull(request.headers["Cookie"])
        assertNull(request.headers["Authorization"])
        assertNull(request.headers["Accept"])
        assertEquals("X and YouTube answer their tags only to a known client", "WhatsApp/2", request.headers["User-Agent"])
    }

    @Test
    fun `follows three redirects and refuses a fourth`() {
        server.enqueue(redirect("/b"))
        server.enqueue(redirect("/c"))
        server.enqueue(redirect("/d"))
        server.enqueue(html("<title>Reached</title>"))
        assertEquals("Reached", fetch("/a")?.title)

        server.enqueue(redirect("/b"))
        server.enqueue(redirect("/c"))
        server.enqueue(redirect("/d"))
        server.enqueue(redirect("/e"))
        server.enqueue(html("<title>Too far</title>"))
        assertNull(fetch("/a"))
    }

    @Test
    fun `refuses a redirect to http, to another port and to an address`() {
        listOf("http://localhost:${server.port}/b", "https://localhost:1/b", "https://127.0.0.1:${server.port}/b", "https://user@localhost:${server.port}/b").forEach { target ->
            server.enqueue(redirect(target))
            assertNull(target, fetch("/a"))
        }
    }

    @Test
    fun `refuses what is not html`() {
        server.enqueue(html("<title>T</title>", type = "application/json"))

        assertNull(fetch())
    }

    @Test
    fun `refuses a page that answers anything but 200`() {
        server.enqueue(MockResponse.Builder().code(404).addHeader("Content-Type", "text/html").body("<title>T</title>").build())

        assertNull(fetch())
    }

    @Test
    fun `a page without a title makes no preview`() {
        server.enqueue(html("<head><meta name=\"robots\" content=\"x\"></head>"))

        assertNull(fetch())
    }

    @Test
    fun `reads only 512 KiB of a page, so a title after that is never seen`() {
        val filler = "<!-- ${"x".repeat(LinkPreviewFetcher.MAX_HTML_BYTES)} -->"
        server.enqueue(html("<head>$filler<title>Late</title></head>"))

        assertNull(fetch())
    }

    @Test
    fun `reads the charset from the meta tag when the header has none`() {
        server.enqueue(
            MockResponse.Builder().code(200).addHeader("Content-Type", "text/html")
                .body(Buffer().write("<meta charset=\"windows-1251\"><title>".toByteArray()).write(byteArrayOf(0xCF.toByte(), 0xF0.toByte())).write("</title>".toByteArray()))
                .build(),
        )

        assertEquals("Пр", fetch()?.title)
    }

    @Test
    fun `drops a picture over 2 MiB and keeps the title`() {
        server.enqueue(html("""<title>T</title><meta property="og:image" content="${url("/i.jpg")}">"""))
        server.enqueue(MockResponse.Builder().code(200).addHeader("Content-Type", "image/jpeg").body(Buffer().write(ByteArray(LinkPreviewFetcher.MAX_IMAGE_BYTES + 1))).build())

        val preview = fetch()

        assertEquals("T", preview?.title)
        assertNull(preview?.thumb)
        assertEquals(0, thumbInputs)
    }

    @Test
    fun `an image that is not an image type is not taken`() {
        server.enqueue(html("""<title>T</title><meta property="og:image" content="${url("/i")}">"""))
        server.enqueue(MockResponse.Builder().code(200).addHeader("Content-Type", "text/html").body("<html>").build())

        assertNull(fetch()?.thumb)
        assertEquals(0, thumbInputs)
    }

    @Test
    fun `hands JPEG, PNG and WebP to the isolated decoder, and nothing else`() {
        val pictures = mapOf(
            jpeg to ImageFormat.JPEG,
            byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) to ImageFormat.PNG,
            "RIFF\u0000\u0000\u0000\u0000WEBPVP8 ".toByteArray(Charsets.ISO_8859_1) to ImageFormat.WEBP,
            "GIF89a".toByteArray() to null,
            "<svg/>".toByteArray() to null,
        )
        pictures.forEach { (bytes, expected) ->
            var asked: ImageFormat? = null
            runBlocking {
                LinkPreviewFetcher.thumbnailOf(bytes) {
                    asked = it.format
                    DecodeResult.Failed(DecodeFailure.TIMEOUT)
                }
            }
            assertEquals(expected, asked)
        }
    }

    @Test
    fun `refuses a start url that is http, has user info or is an address`() {
        runBlocking {
            assertNull(fetcher.fetch("http://localhost:${server.port}/"))
            assertNull(fetcher.fetch("https://u:p@localhost:${server.port}/"))
            assertNull(fetcher.fetch("https://127.0.0.1:${server.port}/"))
            assertNull(fetcher.fetch("https://[::1]:${server.port}/"))
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `the guarded resolver stops a name that resolves to a private address`() {
        val guarded = LinkPreviewFetcher(
            client = LinkPreviewFetcher.newClient(
                gate = ClearnetGate { false },
                dns = GuardedDns(Dns { listOf(InetAddress.getLoopbackAddress()) }),
                builder = OkHttpClient.Builder().sslSocketFactory(tls.clientSocketFactory, tls.trustManager),
            ),
            policy = LinkUrlPolicy(port = server.port, allowSingleLabelHost = true),
            makeThumb = { null },
            ioDispatcher = Dispatchers.IO,
        )
        server.enqueue(html("<title>T</title>"))

        assertNull(runBlocking { guarded.fetch(url()) })
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `readAtMost fails on one byte more only when asked to`() {
        fun source(n: Int) = Buffer().write(ByteArray(n))

        assertEquals(10, LinkPreviewFetcher.readAtMost(source(10), 10, failOnMore = true)?.size)
        assertNull(LinkPreviewFetcher.readAtMost(source(11), 10, failOnMore = true))
        assertEquals(10, LinkPreviewFetcher.readAtMost(source(11), 10, failOnMore = false)?.size)
    }
}

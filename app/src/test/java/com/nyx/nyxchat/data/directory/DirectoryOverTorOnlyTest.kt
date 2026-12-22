package com.nyx.nyxchat.data.directory

import coil3.ImageLoader
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import com.nyx.nyxchat.data.attachments.crypto.TestJpeg
import com.nyx.nyxchat.data.attachments.transfer.TestTls
import com.nyx.nyxchat.domain.model.OrgLogoRef
import com.nyx.nyxchat.domain.model.Result
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Protocol
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The signed directory, an organisation's entry (the refresh before a whistle opens) and its logo
 * reach the mediator only through the [DirectoryTransport], which is Tor's (`docs/protocols/whistles.md`, "Signed directory"):
 * a server that stands for the mediator's clearnet origin, the one [MediatorOriginConfig] names
 * and the pinned clearnet client dials, is never contacted, while the server that stands for
 * the onion service answers every request.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class DirectoryOverTorOnlyTest {

    private val tls = TestTls.localhost()

    /** The mediator's clearnet origin: it must see nothing. */
    private val clearnet = MockWebServer()

    /** The onion service, behind a transport that is not the app's clearnet client. */
    private val onion = MockWebServer()
    private lateinit var transport: LocalDirectoryTransport
    private lateinit var clearnetOrigin: String

    @Before
    fun setUp() {
        clearnet.protocols = listOf(Protocol.HTTP_1_1)
        clearnet.useHttps(tls.serverSocketFactory)
        clearnet.start()
        onion.start()
        clearnetOrigin = clearnet.url("/").toString().trimEnd('/')
        transport = LocalDirectoryTransport(onion.url("/").toString().trimEnd('/'))
    }

    @After
    fun tearDown() {
        clearnet.close()
        onion.close()
    }

    private fun dataSource() = OrgDirectoryDataSource(
        transport = transport,
        verifier = SignedDirectoryVerifier(Ed25519Verifier()),
        originConfig = MediatorOriginConfig(clearnetOrigin),
        clock = DirectoryFixture.validClock,
    )

    @Test
    fun `should fetch the directory and an organisation's entry from the onion transport, and nothing from the clearnet origin`() = runBlocking {
        onion.enqueue(MockResponse.Builder().code(200).addHeader("ETag", "\"v7\"").body(DirectoryFixture.directoryBody()).build())
        onion.enqueue(MockResponse.Builder().code(200).body(DirectoryFixture.entryBody()).build())

        val directory = dataSource().fetchDirectory(etag = null, minVersion = 0L)
        val entry = dataSource().fetchOrganization("org_demo_news", minVersion = 0L)

        assertTrue(directory is Result.Success)
        assertTrue(entry is Result.Success)
        assertEquals(listOf("/orgs", "/orgs/org_demo_news"), transport.paths.map { it.substringBefore('?') })
        assertEquals(2, onion.requestCount)
        assertEquals("The clearnet origin was contacted", 0, clearnet.requestCount)
    }

    @Test
    fun `should fetch a logo from the onion transport, and nothing from the clearnet origin`() {
        val jpeg = TestJpeg.header(64, 64)
        onion.enqueue(MockResponse.Builder().code(200).body(Buffer().write(jpeg)).build())

        val result = runBlocking {
            OrgLogoFetcher(dagger.Lazy<DirectoryTransport> { transport }, MediatorOriginConfig(clearnetOrigin), Dispatchers.IO)
                .create(OrgLogoRef("$clearnetOrigin/orgs/acme/logo"), Options(RuntimeEnvironment.getApplication()), mock<ImageLoader>())!!.fetch() as SourceFetchResult
        }

        assertEquals("image/jpeg", result.mimeType)
        assertEquals(listOf("/orgs/acme/logo"), transport.paths)
        assertEquals("The clearnet origin was contacted", 0, clearnet.requestCount)
    }
}

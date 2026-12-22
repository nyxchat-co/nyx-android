package com.nyx.nyxchat.data.directory

import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.whistle.model.DIRECTORY_CLOCK_SKEW_MS
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

/**
 * Unit tests for [OrgDirectoryDataSource] — what the app will and will not accept from the
 * mediator.
 *
 * The mediator is not trusted here. Every case below is something a compromised or buggy mediator
 * could send, and the assertion is always the same shape: a document that does not verify produces
 * no organisations at all, because a forged entry is a forged DID for a source's first message.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class OrgDirectoryDataSourceTest {

    private lateinit var server: MockWebServer
    private lateinit var dataSource: OrgDirectoryDataSource
    private lateinit var origin: String
    private var now = DirectoryFixture.validClock.now()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        origin = server.url("/").toString().trimEnd('/')
        dataSource = OrgDirectoryDataSource(
            transport = LocalDirectoryTransport(origin),
            verifier = SignedDirectoryVerifier(Ed25519Verifier()),
            originConfig = MediatorOriginConfig(origin),
            clock = { now },
        )
    }

    @After
    fun tearDown() {
        server.close()
    }

    // the happy path

    @Test
    fun `should return a verified directory when the signature checks out`() = runTest {
        // Given
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .addHeader("ETag", ETAG)
                .body(DirectoryFixture.directoryBody())
                .build(),
        )

        // When
        val result = dataSource.fetchDirectory(etag = null, minVersion = 0L)

        // Then
        val fetched = (result as Result.Success).data as DirectoryFetch.Fetched
        assertEquals(ETAG, fetched.etag)
        assertEquals(7L, fetched.document.directory.version)
        assertEquals(listOf("org_demo_news", "org_zero"), fetched.document.directory.orgs.map { it.id })
        assertEquals(DirectoryFixture.keyId, fetched.document.directory.keyId)
    }

    @Test
    fun `should resolve a relative logo path against the mediator origin`() = runTest {
        // Given
        server.enqueue(MockResponse.Builder().code(200).body(DirectoryFixture.directoryBody()).build())

        // When
        val result = dataSource.fetchDirectory(etag = null, minVersion = 0L)

        // Then the URL is absolute and on the pinned host, never on the organisation's own domain
        val orgs = ((result as Result.Success).data as DirectoryFetch.Fetched).document.directory.orgs
        assertEquals("$origin/orgs/org_demo_news/logo.png", orgs[0].logoUrl)
        assertNull(orgs[1].logoUrl)
    }

    @Test
    fun `should send If-None-Match when it has an ETag`() = runTest {
        // Given
        server.enqueue(MockResponse.Builder().code(304).build())

        // When
        dataSource.fetchDirectory(etag = ETAG, minVersion = 0L)

        // Then
        val recorded = server.takeRequest(5, TimeUnit.SECONDS)
        assertEquals(ETAG, recorded?.headers?.get("If-None-Match"))
        assertEquals("/orgs", recorded?.url?.encodedPath)
    }

    @Test
    fun `should report not modified so the caller keeps its cache`() = runTest {
        // Given
        server.enqueue(MockResponse.Builder().code(304).build())

        // When
        val result = dataSource.fetchDirectory(etag = ETAG, minVersion = 0L)

        // Then
        assertEquals(DirectoryFetch.NotModified, (result as Result.Success).data)
    }

    // rejections

    @Test
    fun `should reject a document whose signature does not match the body`() = runTest {
        // Given a document with one character of the description changed after signing
        val tampered = DirectoryFixture.directorySigned().apply {
            getJSONArray("orgs").getJSONObject(0).put("description", "Edited after signing")
        }
        server.enqueue(MockResponse.Builder().code(200).body(tampered.toString()).build())

        // When
        val result = dataSource.fetchDirectory(etag = null, minVersion = 0L)

        // Then
        assertTrue((result as Result.Error).exception is AppError.DirectorySignatureInvalid)
    }

    @Test
    fun `should reject a document signed under a key id this build does not trust`() = runTest {
        // Given a valid signature relabelled with somebody else's key id
        val relabelled = DirectoryFixture.directorySigned().apply {
            getJSONObject("sig").put("key_id", "nyx-dir-attacker-2026")
        }
        server.enqueue(MockResponse.Builder().code(200).body(relabelled.toString()).build())

        // When
        val result = dataSource.fetchDirectory(etag = null, minVersion = 0L)

        // Then
        assertTrue((result as Result.Error).exception is AppError.DirectorySignatureInvalid)
    }

    @Test
    fun `should reject a document that names an algorithm other than Ed25519`() = runTest {
        // Given
        val downgraded = DirectoryFixture.directorySigned().apply {
            getJSONObject("sig").put("alg", "none")
        }
        server.enqueue(MockResponse.Builder().code(200).body(downgraded.toString()).build())

        // When
        val result = dataSource.fetchDirectory(etag = null, minVersion = 0L)

        // Then
        assertTrue((result as Result.Error).exception is AppError.DirectorySignatureInvalid)
    }

    @Test
    fun `should reject a document with no signature envelope at all`() = runTest {
        // Given
        val unsigned = DirectoryFixture.directorySigned().apply { remove("sig") }
        server.enqueue(MockResponse.Builder().code(200).body(unsigned.toString()).build())

        // When
        val result = dataSource.fetchDirectory(etag = null, minVersion = 0L)

        // Then
        assertTrue((result as Result.Error).exception is AppError.DirectorySignatureInvalid)
    }

    @Test
    fun `should reject a body that is not JSON`() = runTest {
        // Given
        server.enqueue(MockResponse.Builder().code(200).body("<html>gateway error</html>").build())

        // When
        val result = dataSource.fetchDirectory(etag = null, minVersion = 0L)

        // Then
        assertTrue((result as Result.Error).exception is AppError.DirectorySignatureInvalid)
    }

    @Test
    fun `should reject a verified document whose version went backwards`() = runTest {
        // Given the genuine, correctly signed document replayed at a device that has already seen
        // a newer one — this is how a suspended organisation gets resurrected
        server.enqueue(MockResponse.Builder().code(200).body(DirectoryFixture.directoryBody()).build())

        // When
        val result = dataSource.fetchDirectory(etag = null, minVersion = 8L)

        // Then
        assertTrue((result as Result.Error).exception is AppError.DirectorySignatureInvalid)
    }

    @Test
    fun `should accept a verified document at exactly the version already seen`() = runTest {
        // Given a revalidation that returns the same version rather than a newer one
        server.enqueue(MockResponse.Builder().code(200).body(DirectoryFixture.directoryBody()).build())

        // When
        val result = dataSource.fetchDirectory(etag = null, minVersion = 7L)

        // Then
        assertTrue(result is Result.Success)
    }

    @Test
    fun `should map a server error onto directory unavailable`() = runTest {
        // Given
        server.enqueue(MockResponse.Builder().code(503).build())

        // When
        val result = dataSource.fetchDirectory(etag = null, minVersion = 0L)

        // Then a retryable failure, distinct from a document that did not verify
        assertTrue((result as Result.Error).exception is AppError.DirectoryUnavailable)
    }

    @Test
    fun `should refuse a redirect off the mediator host and never follow it`() = runTest {
        // Given a mediator that points the directory at another host, which serves a document that
        // verifies. The pins hold for the mediator host only, so following it would read the
        // directory from a host nothing pins.
        MockWebServer().use { elsewhere ->
            elsewhere.start()
            elsewhere.enqueue(MockResponse.Builder().code(200).body(DirectoryFixture.directoryBody()).build())
            server.enqueue(
                MockResponse.Builder()
                    .code(302)
                    .addHeader("Location", elsewhere.url("/orgs").toString())
                    .build(),
            )

            // When
            val result = dataSource.fetchDirectory(etag = null, minVersion = 0L)

            // Then a retryable failure, and the other host is never asked
            assertTrue((result as Result.Error).exception is AppError.DirectoryUnavailable)
            assertEquals(0, elsewhere.requestCount)
        }
    }

    @Test
    fun `should refuse a redirect on the pre-open entry fetch`() = runTest {
        // Given a permanent redirect, which a client following redirects would take as well
        MockWebServer().use { elsewhere ->
            elsewhere.start()
            elsewhere.enqueue(MockResponse.Builder().code(200).body(DirectoryFixture.entryBody()).build())
            server.enqueue(
                MockResponse.Builder()
                    .code(308)
                    .addHeader("Location", elsewhere.url("/orgs/org_demo_news").toString())
                    .build(),
            )

            // When
            val result = dataSource.fetchOrganization("org_demo_news", minVersion = 0L)

            // Then
            assertTrue((result as Result.Error).exception is AppError.DirectoryUnavailable)
            assertEquals(0, elsewhere.requestCount)
        }
    }

    @Test
    fun `should map a transport failure onto directory unavailable`() = runTest {
        // Given a server that is not there any more
        server.close()

        // When
        val result = dataSource.fetchDirectory(etag = null, minVersion = 0L)

        // Then
        assertTrue((result as Result.Error).exception is AppError.DirectoryUnavailable)
    }

    // single entry

    @Test
    fun `should return the single verified entry for a known organisation`() = runTest {
        // Given
        server.enqueue(MockResponse.Builder().code(200).body(DirectoryFixture.entryBody()).build())

        // When
        val result = dataSource.fetchOrganization("org_demo_news", minVersion = 0L)

        // Then
        val organization = (result as Result.Success).data
        assertEquals("org_demo_news", organization.id)
        assertTrue(organization.active)

        val recorded = server.takeRequest(5, TimeUnit.SECONDS)
        assertEquals("/orgs/org_demo_news", recorded?.url?.encodedPath)
    }

    @Test
    fun `should reject a single-entry document that answers with a different organisation`() = runTest {
        // Given the genuine entry document, requested under a different id
        server.enqueue(MockResponse.Builder().code(200).body(DirectoryFixture.entryBody()).build())

        // When
        val result = dataSource.fetchOrganization("org_zero", minVersion = 0L)

        // Then
        assertTrue((result as Result.Error).exception is AppError.DirectorySignatureInvalid)
    }

    @Test
    fun `should map an unknown organisation onto directory unavailable`() = runTest {
        // Given
        server.enqueue(MockResponse.Builder().code(404).build())

        // When
        val result = dataSource.fetchOrganization("org_missing", minVersion = 0L)

        // Then
        assertTrue((result as Result.Error).exception is AppError.DirectoryUnavailable)
    }

    @Test
    fun `should refuse an organisation id that could escape the orgs path`() = runTest {
        // When — never reaches the network
        val result = dataSource.fetchOrganization("../admin/orgs", minVersion = 0L)

        // Then
        assertTrue((result as Result.Error).exception is AppError.ValidationError)
    }

    // body size cap

    @Test
    fun `should refuse a response larger than the size cap`() = runTest {
        // Given a body well past 2 MiB. A directory this size is not a directory; without the cap
        // a hostile or misconfigured host could answer with an endless stream and OOM the process.
        val oversized = "x".repeat(3 * 1024 * 1024)
        server.enqueue(MockResponse.Builder().code(200).body(oversized).build())

        // When
        val result = dataSource.fetchDirectory(etag = null, minVersion = 0L)

        // Then a transport-shaped failure, not a signature one: nothing was verified
        assertTrue((result as Result.Error).exception is AppError.DirectoryUnavailable)
    }

    @Test
    fun `should refuse an oversized response that declares no length`() = runTest {
        // Given a chunked body, which arrives with no Content-Length at all. This is the case the
        // cheap header check cannot see and the bounded read has to catch on its own - and it is
        // also the shape a host would use to stream at the client indefinitely.
        val oversized = okio.Buffer().writeUtf8("x".repeat(3 * 1024 * 1024))
        server.enqueue(MockResponse.Builder().code(200).chunkedBody(oversized, 64 * 1024).build())

        // When
        val result = dataSource.fetchDirectory(etag = null, minVersion = 0L)

        // Then
        assertTrue((result as Result.Error).exception is AppError.DirectoryUnavailable)
    }

    @Test
    fun `should accept a normal-sized document`() = runTest {
        // Given the real fixture, comfortably under the cap
        server.enqueue(MockResponse.Builder().code(200).body(DirectoryFixture.directoryBody()).build())

        // When
        val result = dataSource.fetchDirectory(etag = null, minVersion = 0L)

        // Then
        assertTrue(result is Result.Success)
    }

    // unconfigured origin

    @Test
    fun `should report the directory unavailable when no mediator origin was resolved`() = runTest {
        // Given a build whose BASE_URL_WEBSOCKET could not be parsed into an origin
        val unconfigured = OrgDirectoryDataSource(
            transport = LocalDirectoryTransport(origin),
            verifier = SignedDirectoryVerifier(Ed25519Verifier()),
            originConfig = MediatorOriginConfig(null),
            clock = { now },
        )

        // When
        val list = unconfigured.fetchDirectory(etag = null, minVersion = 0L)
        val entry = unconfigured.fetchOrganization("org_demo_news", minVersion = 0L)

        // Then it degrades to a handled state instead of throwing out of the Hilt graph
        assertTrue((list as Result.Error).exception is AppError.DirectoryUnavailable)
        assertTrue((entry as Result.Error).exception is AppError.DirectoryUnavailable)
    }

    // expiry

    @Test
    fun `should refuse an expired list as expired rather than as a forgery`() = runTest {
        // Given a correctly signed document, fetched after its expires_at plus the clock skew
        now = DirectoryFixture.expiresAt + DIRECTORY_CLOCK_SKEW_MS + 1
        server.enqueue(MockResponse.Builder().code(200).body(DirectoryFixture.directoryBody()).build())

        // When
        val result = dataSource.fetchDirectory(etag = null, minVersion = 0L)

        // Then
        assertTrue((result as Result.Error).exception is AppError.DirectoryExpired)
    }

    @Test
    fun `should refuse an expired entry before a whistle opens`() = runTest {
        // Given
        now = DirectoryFixture.expiresAt + DIRECTORY_CLOCK_SKEW_MS + 1
        server.enqueue(MockResponse.Builder().code(200).body(DirectoryFixture.entryBody()).build())

        // When
        val result = dataSource.fetchOrganization("org_demo_news", minVersion = 0L)

        // Then
        assertTrue((result as Result.Error).exception is AppError.DirectoryExpired)
    }

    // conditional requests

    @Test
    fun `should refuse a 304 answer to a request that asked no question`() = runTest {
        // Given a mediator answering the unconditional single-entry fetch with "not modified".
        // Treating that as a cache hit would hand an empty body to the verifier.
        server.enqueue(MockResponse.Builder().code(304).build())

        // When
        val result = dataSource.fetchOrganization("org_demo_news", minVersion = 0L)

        // Then
        assertTrue((result as Result.Error).exception is AppError.DirectoryUnavailable)
    }

    @Test
    fun `should send no If-None-Match on the pre-open entry fetch`() = runTest {
        // Given
        server.enqueue(MockResponse.Builder().code(200).body(DirectoryFixture.entryBody()).build())

        // When
        dataSource.fetchOrganization("org_demo_news", minVersion = 0L)

        // Then this call exists to learn whether the entry changed; revalidating would answer the
        // wrong question
        val recorded = server.takeRequest(5, TimeUnit.SECONDS)
        assertNull(recorded?.headers?.get("If-None-Match"))
    }

    // body mutation

    @Test
    fun `should refuse a document whose body was edited after signing`() = runTest {
        // Given a logo URL redirected to another host after the signature was produced. The
        // signature check catches it before any field is even looked at, which is the point:
        // shape validation never runs on bytes that did not verify.
        val edited = DirectoryFixture.directorySigned()
            .also { it.getJSONArray("orgs").getJSONObject(0).put("logo_url", "//evil.example/logo.png") }
            .toString()
        server.enqueue(MockResponse.Builder().code(200).body(edited).build())

        // When
        val result = dataSource.fetchDirectory(etag = null, minVersion = 0L)

        // Then
        assertTrue((result as Result.Error).exception is AppError.DirectorySignatureInvalid)
    }

    private companion object {
        const val ETAG = "\"sha256:2b1c0f\""
    }
}

package com.nyx.nyxchat.data.directory

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Unit tests for [OrgDirectoryCache].
 *
 * The one that matters is "a tampered cache is discarded". App storage is not a trust boundary —
 * on a rooted or backed-up device it is writable — so the signature has to be checked on the way
 * out as well as on the way in. Without that, an attacker who can write one file gets to choose
 * which DID a source's first message is encrypted for.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class OrgDirectoryCacheTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private lateinit var cacheDir: File
    private lateinit var cache: OrgDirectoryCache

    private val verifier = SignedDirectoryVerifier(Ed25519Verifier())

    @Before
    fun setUp() {
        cacheDir = File(temporaryFolder.root, "directory")
        cache = OrgDirectoryCache(cacheDir, verifier, MediatorOriginConfig(ORIGIN))
    }

    @Test
    fun `should return nothing when there is no cached document`() = runTest {
        assertNull(cache.load())
    }

    @Test
    fun `should round-trip a verified document with its ETag`() = runTest {
        // Given
        val document = verify(DirectoryFixture.directoryBody())

        // When
        cache.store(document, ETAG, FETCHED_AT)
        val loaded = cache.load()

        // Then
        assertNotNull(loaded)
        assertEquals(ETAG, loaded!!.etag)
        assertEquals(FETCHED_AT, loaded.fetchedAt)
        assertEquals(7L, loaded.document.directory.version)
        assertEquals(listOf("org_demo_news", "org_zero"), loaded.document.directory.orgs.map { it.id })
    }

    @Test
    fun `should still load a document whose expires_at has passed`() = runTest {
        // Given a document stored while it was valid, read back long after
        cache.store(verify(DirectoryFixture.directoryBody()), ETAG, FETCHED_AT)

        // When
        val loaded = cache.load()

        // Then open threads keep reading the organisation's DID from it
        assertNotNull(loaded)
        assertTrue(loaded!!.document.directory.isExpired(System.currentTimeMillis()))
    }

    @Test
    fun `should create the cache folder on first write`() = runTest {
        // Given a folder that does not exist yet
        assertFalse(cacheDir.exists())

        // When
        cache.store(verify(DirectoryFixture.directoryBody()), ETAG, FETCHED_AT)

        // Then
        assertTrue(File(cacheDir, "directory.json").isFile)
    }

    @Test
    fun `should discard a cached document that has been tampered with`() = runTest {
        // Given a cache someone edited on disk after it was written
        cache.store(verify(DirectoryFixture.directoryBody()), ETAG, FETCHED_AT)
        val documentFile = File(cacheDir, "directory.json")
        documentFile.writeText(
            documentFile.readText().replace("did:peer:2.Ez6LSghwSE437", "did:peer:2.Ez6LSattacker0000"),
        )

        // When
        val loaded = cache.load()

        // Then it is neither returned nor left behind to be re-checked every launch
        assertNull(loaded)
        assertFalse(documentFile.exists())
    }

    @Test
    fun `should discard a cached document that is truncated`() = runTest {
        // Given
        cache.store(verify(DirectoryFixture.directoryBody()), ETAG, FETCHED_AT)
        val documentFile = File(cacheDir, "directory.json")
        documentFile.writeText(documentFile.readText().take(100))

        // When / Then
        assertNull(cache.load())
    }

    @Test
    fun `should replace a previously cached document`() = runTest {
        // Given the full directory cached
        cache.store(verify(DirectoryFixture.directoryBody()), ETAG, FETCHED_AT)

        // When the single-entry document replaces it
        cache.store(verify(DirectoryFixture.entryBody()), "\"sha256:other\"", FETCHED_AT + 1)

        // Then
        val loaded = cache.load()
        assertEquals(listOf("org_demo_news"), loaded?.document?.directory?.orgs?.map { it.id })
        assertEquals("\"sha256:other\"", loaded?.etag)
    }

    @Test
    fun `should leave no temporary file behind after a write`() = runTest {
        // Given / When
        cache.store(verify(DirectoryFixture.directoryBody()), ETAG, FETCHED_AT)

        // Then a reader can never observe a half-written document
        assertFalse(File(cacheDir, "directory.json.tmp").exists())
        assertFalse(File(cacheDir, "directory.meta.json.tmp").exists())
    }

    @Test
    fun `should survive a metadata file that is not readable JSON`() = runTest {
        // Given a good document next to a corrupted meta file
        cache.store(verify(DirectoryFixture.directoryBody()), ETAG, FETCHED_AT)
        File(cacheDir, "directory.meta.json").writeText("{not json")

        // When
        val loaded = cache.load()

        // Then the document still loads; it simply revalidates unconditionally next time
        assertNotNull(loaded)
        assertNull(loaded!!.etag)
        assertEquals(0L, loaded.fetchedAt)
    }

    @Test
    fun `should clear both files`() = runTest {
        // Given
        cache.store(verify(DirectoryFixture.directoryBody()), ETAG, FETCHED_AT)

        // When
        cache.clear()

        // Then
        assertFalse(File(cacheDir, "directory.json").exists())
        assertFalse(File(cacheDir, "directory.meta.json").exists())
        assertNull(cache.load())
    }

    private fun verify(body: String): VerifiedDirectoryDocument = verifier.verify(
        body.toByteArray(Charsets.UTF_8),
        ORIGIN,
        minVersion = 0L,
        freshAt = DirectoryFixture.validClock.now(),
    )

    private companion object {
        const val ORIGIN = "https://mediator.example.org"
        const val ETAG = "\"sha256:2b1c0f\""
        const val FETCHED_AT = 1_700_000_000_000L
    }
}

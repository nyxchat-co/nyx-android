package com.nyx.nyxchat.data.directory

import com.nyx.nyxchat.domain.whistle.model.DIRECTORY_CLOCK_SKEW_MS
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Unit tests for [SignedDirectoryVerifier]'s field-shape rules.
 *
 * The signature check is stubbed to pass here on purpose. Verification runs first in production,
 * so with a real verifier a malformed document would be refused for its broken signature and these
 * rules would never execute — which is the correct behaviour but useless coverage. Stubbing the
 * signature isolates the second line of defence: what happens if a document is genuinely signed
 * and still says something the app must not act on.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class SignedDirectoryVerifierTest {

    private val ed25519Verifier: Ed25519Verifier = mock<Ed25519Verifier>().also {
        whenever(it.verify(any(), any(), any())).thenReturn(true)
    }

    private val verifier = SignedDirectoryVerifier(ed25519Verifier)

    // the happy path

    @Test
    fun `should map a verified document onto domain organisations`() {
        // When
        val document = verify(DirectoryFixture.directoryBody())

        // Then
        val directory = document.directory
        assertEquals(7L, directory.version)
        assertEquals("2026-08-23T08:30:00Z", directory.generatedAt)
        assertEquals(DirectoryFixture.expiresAt, directory.expiresAt)
        assertEquals(DirectoryFixture.keyId, directory.keyId)
        assertEquals(2, directory.orgs.size)

        val demo = directory.orgs.first()
        assertEquals("org_demo_news", demo.id)
        assertEquals("Demo News \"Desk\"", demo.name)
        assertEquals(listOf("corruption", "politics"), demo.topics)
        assertEquals(listOf("RS", "DE"), demo.countries)
        assertEquals(listOf("en", "sr", "de"), demo.languages)
        assertEquals("$ORIGIN/orgs/org_demo_news/logo.png", demo.logoUrl)
        assertEquals(90, demo.retentionDays)
        assertTrue(demo.verified)
        assertTrue(demo.active)
        assertEquals("manual", demo.verification?.method)
        assertNull(demo.verification?.didWeb)
    }

    @Test
    fun `should keep the raw bytes that verified so the cache can re-check them`() {
        // Given
        val body = DirectoryFixture.directoryBody()

        // When
        val document = verify(body)

        // Then
        assertEquals(body, String(document.rawBytes, Charsets.UTF_8))
    }

    @Test
    fun `should carry nulls through for an entry with nothing optional filled in`() {
        // When
        val zero = verify(DirectoryFixture.directoryBody()).directory.orgs[1]

        // Then
        assertEquals("org_zero", zero.id)
        assertNull(zero.logoUrl)
        assertNull(zero.website)
        assertNull(zero.verification)
        assertNull(zero.retentionDays)
        assertEquals("", zero.description)
        assertEquals(emptyList<String>(), zero.topics)
        assertTrue(!zero.active)
    }

    // field shapes

    @Test
    fun `should read kind, topics and countries, upper-casing the country codes`() {
        // When
        val org = verify(
            mutateFirstOrg {
                it.put("kind", "ngo")
                it.put("topics", JSONArray().put("corruption").put("telepathy"))
                it.put("countries", JSONArray().put("rs").put("BA"))
            },
        ).directory.orgs.first()

        // Then — a topic this build does not know is kept for the screens to leave out
        assertEquals("ngo", org.kind)
        assertEquals(listOf("corruption", "telepathy"), org.topics)
        assertEquals(listOf("RS", "BA"), org.countries)
    }

    @Test
    fun `should reject two entries sharing one organisation id`() {
        // Given a document where refreshing "org_demo_news" before opening would be ambiguous
        val body = DirectoryFixture.directorySigned().apply {
            val orgs = getJSONArray("orgs")
            orgs.put(JSONObject(orgs.getJSONObject(0).toString()))
        }.toString()

        // When / Then
        assertRejected(body)
    }

    @Test
    fun `should reject a document with no orgs array`() {
        assertRejected(DirectoryFixture.directorySigned().apply { remove("orgs") }.toString())
    }

    @Test
    fun `should reject a document whose version is not an integer`() {
        assertRejected(DirectoryFixture.directorySigned().apply { put("version", "seven") }.toString())
    }

    @Test
    fun `should accept http and https links whatever their case`() {
        // Given
        val document = verify(mutateFirstOrg { it.put("website", "HTTPS://example.org/news") })

        // Then the scheme comparison is case-insensitive, as schemes are
        assertEquals("HTTPS://example.org/news", document.directory.orgs.first().website)
    }

    // rollback

    @Test
    fun `should reject a verified document older than the highest version already seen`() {
        assertThrows(DirectoryRejectedException::class.java) {
            verify(DirectoryFixture.directoryBody(), minVersion = 8L)
        }
    }

    @Test
    fun `should accept a verified document newer than the highest version already seen`() {
        val document = verify(DirectoryFixture.directoryBody(), minVersion = 6L)
        assertEquals(7L, document.directory.version)
    }

    // timestamps and freshness

    @Test
    fun `should reject a document whose timestamps are missing or not the one spelling`() {
        val bodies = listOf("generated_at", "expires_at").flatMap { member ->
            listOf(
                DirectoryFixture.directorySigned().apply { remove(member) },
                DirectoryFixture.directorySigned().apply { put(member, "2026-09-22T08:30:00+00:00") },
                DirectoryFixture.directorySigned().apply { put(member, 1_790_065_800) },
            )
        }

        bodies.forEach { assertRejected(it.toString()) }
    }

    @Test
    fun `should hold the validity to after generated_at and at most 45 days`() {
        // Given the fixture's generated_at of 2026-08-23T08:30:00Z
        fun withExpiry(expiresAt: String) = DirectoryFixture.directorySigned().apply { put("expires_at", expiresAt) }.toString()

        // Then exactly 45 days passes; a second more, an equal and an earlier expiry do not
        assertEquals(7L, verify(withExpiry("2026-10-07T08:30:00Z")).directory.version)
        listOf("2026-10-07T08:30:01Z", "2026-08-23T08:30:00Z", "2026-08-23T08:29:59Z").forEach {
            assertRejected(withExpiry(it))
        }
    }

    @Test
    fun `should accept a fetched document up to the clock skew past its expiry and refuse it a millisecond later`() {
        val lastAccepted = DirectoryFixture.expiresAt + DIRECTORY_CLOCK_SKEW_MS

        assertEquals(7L, verify(DirectoryFixture.directoryBody(), freshAt = lastAccepted).directory.version)
        assertThrows(DirectoryExpiredException::class.java) {
            verify(DirectoryFixture.directoryBody(), freshAt = lastAccepted + 1)
        }
    }

    @Test
    fun `should accept an expired document when no freshAt is given`() {
        val document = verify(DirectoryFixture.directoryBody(), freshAt = null)

        assertEquals(7L, document.directory.version)
    }

    // signature envelope

    @Test
    fun `should reject a document whose signature does not verify`() {
        // Given a verifier that says no, whatever the shape of the document
        val rejecting: Ed25519Verifier = mock<Ed25519Verifier>().also {
            whenever(it.verify(any(), any(), any())).thenReturn(false)
        }

        // When / Then
        assertThrows(DirectoryRejectedException::class.java) {
            SignedDirectoryVerifier(rejecting)
                .verify(DirectoryFixture.directoryBody().toByteArray(Charsets.UTF_8), ORIGIN, 0L, null)
        }
    }

    @Test
    fun `should reject a signature envelope with no key id`() {
        assertRejected(DirectoryFixture.directorySigned().apply { getJSONObject("sig").remove("key_id") }.toString())
    }

    private fun verify(
        body: String,
        minVersion: Long = 0L,
        freshAt: Long? = DirectoryFixture.validClock.now(),
    ): VerifiedDirectoryDocument = verifier.verify(body.toByteArray(Charsets.UTF_8), ORIGIN, minVersion, freshAt)

    private fun assertRejected(body: String) {
        assertThrows(DirectoryRejectedException::class.java) { verify(body) }
    }

    private fun mutateFirstOrg(mutate: (JSONObject) -> Unit): String = DirectoryFixture.directorySigned()
        .also { mutate(it.getJSONArray("orgs").getJSONObject(0)) }
        .toString()

    private companion object {
        const val ORIGIN = "https://mediator.example.org"
    }

    @Test
    fun `should reject an organisation entry whose field is malformed or points off the mediator host`() {
        val mutations: Map<String, (JSONObject) -> Unit> = mapOf(
            "id not lowercase alphanumeric" to { it.put("id", "Org Demo News") },
            "id too short" to { it.put("id", "ab") },
            "DID that is not a did peer 2" to { it.put("did", "did:web:evil.example") },
            // A `//host/path` logo resolves against the page scheme, not the origin, and would tell a
            // third party which organisation this device is looking at.
            "protocol-relative logo" to { it.put("logo_url", "//evil.example/logo.png") },
            "absolute logo on another host" to { it.put("logo_url", "https://evil.example/logo.png") },
            "no name" to { it.put("name", JSONObject.NULL) },
            // optString would happily coerce a boolean `did` to the text "false"
            "wrong JSON type" to { it.put("did", false) },
            "topics holding a non-string" to { it.put("topics", JSONArray().put(7)) },
            "countries holding a non-string" to { it.put("countries", JSONArray().put(7)) },
            "active that is not a boolean" to { it.put("active", "yes") },
            // The grammar is integers only, so a float is a document this client cannot reproduce the
            // canonical bytes for - and therefore cannot honestly claim to have verified.
            "float anywhere" to { it.put("retention_days", 1.5) },
            // `website` becomes a tappable outbound link, so a scheme the system resolves to an
            // arbitrary component turns a directory listing into a launcher.
            "javascript website" to { it.put("website", "javascript:alert(1)") },
            "intent policy URL" to { it.put("policy_url", "intent://evil#Intent;scheme=x;end") },
            "file scheme link" to { it.put("website", "file:///data/data/com.nyx.nyxchat/databases") },
            "scheme-less link" to { it.put("website", "example.org/news") },
        )

        mutations.forEach { (case, mutate) ->
            assertThrows(case, DirectoryRejectedException::class.java) { verify(mutateFirstOrg(mutate)) }
        }
    }
}

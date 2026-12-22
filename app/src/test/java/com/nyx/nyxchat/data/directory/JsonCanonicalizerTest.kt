package com.nyx.nyxchat.data.directory

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.security.MessageDigest

/**
 * Unit tests for [JsonCanonicalizer] — the byte-for-byte agreement with the Rust signer.
 *
 * The signature covers canonical bytes, so any disagreement between the two implementations shows
 * up as "every directory fails to verify", with no clue as to why. The fixture cases below are
 * the same vector the mediator's test suite checks; the hand-written ones pin the individual
 * rules so a regression names the rule it broke.
 *
 * Runs under Robolectric for Android's `org.json`, which is the parser the production code uses.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class JsonCanonicalizerTest {

    // the shared cross-implementation vector

    @Test
    fun `should produce the fixture bytes when canonicalising the directory without its signature`() {
        // Given the signed document with `sig` removed, which is what the signer signed over
        val document = DirectoryFixture.directorySigned().apply { remove("sig") }

        // When
        val canonical = JsonCanonicalizer.canonicalize(document)

        // Then the bytes match the vector exactly, not merely the parsed value
        assertArrayEquals(DirectoryFixture.directoryCanonical.toByteArray(Charsets.UTF_8), canonical)
        assertEquals(DirectoryFixture.directoryCanonicalSha256, sha256Hex(canonical))
    }

    @Test
    fun `should produce the fixture bytes when canonicalising the single entry without its signature`() {
        // Given
        val document = DirectoryFixture.entrySigned().apply { remove("sig") }

        // When
        val canonical = JsonCanonicalizer.canonicalize(document)

        // Then
        assertArrayEquals(DirectoryFixture.entryCanonical.toByteArray(Charsets.UTF_8), canonical)
    }

    // key ordering

    @Test
    fun `should sort object keys by UTF-16 code units`() {
        // Given keys deliberately inserted out of order, mixing case and digits
        val document = JSONObject().apply {
            put("b", 1)
            put("A", 2)
            put("a", 3)
            put("B", 4)
            put("0", 5)
            put("_", 6)
        }

        // When
        val canonical = canonicalText(document)

        // Then uppercase sorts before lowercase and '_' (0x5F) before 'a' (0x61)
        assertEquals("""{"0":5,"A":2,"B":4,"_":6,"a":3,"b":1}""", canonical)
    }

    @Test
    fun `should sort nested object keys independently of their parent`() {
        // Given
        val document = JSONObject().apply {
            put(
                "z",
                JSONObject().apply {
                    put("b", 1)
                    put("a", 2)
                },
            )
            put("a", 3)
        }

        // When
        val canonical = canonicalText(document)

        // Then
        assertEquals("""{"a":3,"z":{"a":2,"b":1}}""", canonical)
    }

    // string escaping

    @Test
    fun `should escape only quote backslash and the named control characters`() {
        // Given a string holding every character the grammar gives a named escape
        val raw = "q:\" b:\\ f:\u000C n:\n r:\r t:\t bs:\b"
        val document = JSONObject().apply { put("s", raw) }

        // When
        val canonical = canonicalText(document)

        // Then
        assertEquals(
            """{"s":"q:\" b:\\ f:\f n:\n r:\r t:\t bs:\b"}""",
            canonical,
        )
    }

    @Test
    fun `should escape other control characters as lowercase four-digit sequences`() {
        // Given control characters with no named escape, at both ends of the range
        val document = JSONObject().apply { put("s", "\u0000\u0001\u001F") }

        // When
        val canonical = canonicalText(document)

        // Then lowercase hex, four digits, always
        assertEquals("""{"s":"\u0000\u0001\u001f"}""", canonical)
    }

    @Test
    fun `should leave non-ASCII and HTML-significant characters literal`() {
        // Given text a naive escaper would mangle: Cyrillic, diacritics, an em dash, a tick,
        // and the three characters HTML-oriented encoders like to escape
        val document = JSONObject().apply {
            put("s", "Šaptač Центар — ✓ & < >")
        }

        // When
        val canonical = canonicalText(document)

        // Then everything is written as-is and encoded as UTF-8
        assertEquals("""{"s":"Šaptač Центар — ✓ & < >"}""", canonical)
    }

    @Test
    fun `should escape a key the same way it escapes a value`() {
        // Given
        val document = JSONObject().apply { put("a\"b", 1) }

        // When
        val canonical = canonicalText(document)

        // Then
        assertEquals("""{"a\"b":1}""", canonical)
    }

    // values

    @Test
    fun `should write literals and integers without whitespace`() {
        // Given
        val document = JSONObject().apply {
            put("t", true)
            put("f", false)
            put("n", JSONObject.NULL)
            put("i", 90)
            put("neg", -7)
            put("big", 9007199254740993L)
            put("arr", org.json.JSONArray(listOf(1, 2, 3)))
            put("empty", org.json.JSONArray())
        }

        // When
        val canonical = canonicalText(document)

        // Then
        assertEquals(
            """{"arr":[1,2,3],"big":9007199254740993,"empty":[],"f":false,"i":90,"n":null,"neg":-7,"t":true}""",
            canonical,
        )
    }

    @Test
    fun `should reject a non-integral number`() {
        // Given a document with a float, which the directory grammar forbids outright
        val document = JSONObject("""{"rate":1.5}""")

        // When / Then
        val failure = assertThrows(JsonCanonicalizationException::class.java) {
            JsonCanonicalizer.canonicalize(document)
        }
        assertEquals(true, failure.message?.contains("integers only"))
    }

    @Test
    fun `should reject a number too large to be an integer`() {
        // Given a value org.json can only represent as a Double
        val document = JSONObject("""{"huge":99999999999999999999}""")

        // When / Then
        assertThrows(JsonCanonicalizationException::class.java) {
            JsonCanonicalizer.canonicalize(document)
        }
    }

    private fun canonicalText(document: JSONObject): String = String(JsonCanonicalizer.canonicalize(document), Charsets.UTF_8)

    private fun sha256Hex(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes)
        .joinToString("") { "%02x".format(it) }
}

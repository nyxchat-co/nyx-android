package com.nyx.nyxchat.data.directory

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Base64

/**
 * Unit tests for [Ed25519Verifier] and [DirectoryTrustAnchors].
 *
 * These are the tests that would catch a trust anchor being mistyped, dropped, or quietly widened.
 * The signature cases use the shared fixture, so a Tink upgrade that changed verification
 * behaviour would fail here rather than in production.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class Ed25519VerifierTest {

    private val verifier = Ed25519Verifier()

    @Test
    fun `should verify the fixture directory signature`() {
        // Given the canonical bytes the signer signed
        val message = DirectoryFixture.directoryCanonical.toByteArray(Charsets.UTF_8)

        // When / Then
        assertTrue(verifier.verify(DirectoryFixture.keyId, message, DirectoryFixture.directorySignature))
    }

    @Test
    fun `should verify the fixture single-entry signature`() {
        // Given
        val message = DirectoryFixture.entryCanonical.toByteArray(Charsets.UTF_8)

        // When / Then
        assertTrue(verifier.verify(DirectoryFixture.keyId, message, DirectoryFixture.entrySignature))
    }

    @Test
    fun `should reject a message with a single flipped byte`() {
        // Given the canonical bytes with one bit changed somewhere in the middle
        val message = DirectoryFixture.directoryCanonical.toByteArray(Charsets.UTF_8)
        message[message.size / 2] = (message[message.size / 2].toInt() xor 0x01).toByte()

        // When / Then
        assertFalse(verifier.verify(DirectoryFixture.keyId, message, DirectoryFixture.directorySignature))
    }

    @Test
    fun `should reject a signature with a single flipped byte`() {
        // Given a signature that decodes to 64 bytes but is not the right 64 bytes
        val raw = Base64.getUrlDecoder().decode(DirectoryFixture.directorySignature)
        raw[0] = (raw[0].toInt() xor 0x01).toByte()
        val tampered = Base64.getUrlEncoder().withoutPadding().encodeToString(raw)

        // When / Then
        assertFalse(
            verifier.verify(
                DirectoryFixture.keyId,
                DirectoryFixture.directoryCanonical.toByteArray(Charsets.UTF_8),
                tampered,
            ),
        )
    }

    @Test
    fun `should reject an unknown key id even when the signature itself is valid`() {
        // Given a key id this build ships no anchor for
        val message = DirectoryFixture.directoryCanonical.toByteArray(Charsets.UTF_8)

        // When / Then — a mediator cannot introduce its own signing key by naming it
        assertFalse(verifier.verify("nyx-dir-attacker-2026", message, DirectoryFixture.directorySignature))
    }

    @Test
    fun `should reject a signature that is not valid base64url`() {
        // Given
        val message = DirectoryFixture.directoryCanonical.toByteArray(Charsets.UTF_8)

        // When / Then
        assertFalse(verifier.verify(DirectoryFixture.keyId, message, "not base64url!!"))
    }

    @Test
    fun `should reject a signature of the wrong length`() {
        // Given valid base64url that decodes to something other than 64 bytes
        val short = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32))

        // When / Then
        assertFalse(
            verifier.verify(
                DirectoryFixture.keyId,
                DirectoryFixture.directoryCanonical.toByteArray(Charsets.UTF_8),
                short,
            ),
        )
    }

    // trust anchors

    @Test
    fun `should hold the development key the fixture was signed with`() {
        // Given / When
        val key = DirectoryTrustAnchors.publicKeyFor(DirectoryFixture.keyId)

        // Then the compiled-in anchor is byte-identical to the fixture's public key
        assertNotNull(key)
        assertArrayEquals(Base64.getUrlDecoder().decode(DirectoryFixture.publicKeyB64Url), key)
        assertEquals(32, key!!.size)
    }

    @Test
    fun `should hold no anchor for an unknown key id`() {
        assertNull(DirectoryTrustAnchors.publicKeyFor("nyx-dir-attacker-2026"))
    }

    @Test
    fun `should expose every anchor as a decodable 32-byte key`() {
        // Given / When / Then — a mistyped constant would otherwise only surface as a live
        // directory that silently stops verifying
        DirectoryTrustAnchors.knownKeyIds().forEach { keyId ->
            val key = DirectoryTrustAnchors.publicKeyFor(keyId)
            assertNotNull("Anchor $keyId does not decode to a key", key)
            assertEquals(32, key!!.size)
        }
    }
}

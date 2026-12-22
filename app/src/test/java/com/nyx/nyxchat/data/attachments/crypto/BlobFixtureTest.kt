package com.nyx.nyxchat.data.attachments.crypto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Base64

/**
 * [BlobCipher] against the shared `nyx-blob-1` vectors (`docs/protocols/attachments.md`, "Blob format `nyx-blob-1`").
 *
 * The vectors were written by [BlobFixtureGenerator] with [NyxBlobReference], and the gateway's
 * Rust implementation checks itself against the same file, so a pass here means the Kotlin
 * implementation agrees with both.
 */
class BlobFixtureTest {

    private val cipher = BlobCipher()

    @Test
    fun `should be the committed fixture whose hash attachments md records`() {
        // The gateway commits this file byte for byte; a change here has to be made there too.
        assertEquals(FIXTURE_SHA256, NyxBlobReference.hex(NyxBlobReference.sha256(BlobFixture.bytes)))
        assertEquals("nyx-blob-1", BlobFixture.format)
    }

    @Test
    fun `should cover every case attachments md lists`() {
        val positives = BlobFixture.positive.map { it.size }
        listOf(0, 1, 65_535, 65_536, 65_537, 200_000).forEach { assertTrue("no positive case of size $it", it in positives) }
        assertTrue(BlobFixture.positive.any { it.paddedSize == 2_097_152 })

        val expectedErrors = BlobFixture.negative.map { it.expectedError }.toSet()
        listOf(
            "truncated",
            "chunk_authentication",
            "non_zero_padding",
            "commitment_mismatch",
            "invalid_parameters",
            "unsupported_version",
            "unsupported_chunk_size",
        ).forEach { assertTrue("no negative case for $it", it in expectedErrors) }
    }

    @Test
    fun `should reproduce every positive vector byte for byte when encrypting`() {
        BlobFixture.positive.forEach { case ->
            // When
            val output = ByteArrayOutputStream()
            val result = cipher.encryptWithSalt(
                ByteArrayInputStream(case.content()),
                output,
                case.key,
                case.size.toLong(),
                case.paddedSize.toLong(),
                case.salt,
            )
            val objectBytes = output.toByteArray()

            // Then
            assertEquals("$case ct_size", case.ciphertextSize, objectBytes.size)
            assertEquals("$case ct_size", case.ciphertextSize.toLong(), result.ciphertextSize)
            assertEquals("$case ct_size formula", case.ciphertextSize.toLong(), NyxBlob.ciphertextSize(case.paddedSize.toLong()))
            assertEquals("$case chunk count", case.chunkCount, NyxBlob.chunkCount(case.paddedSize.toLong()))
            assertArrayEquals("$case header", case.header, objectBytes.copyOf(NyxBlob.HEADER_SIZE))
            assertArrayEquals("$case digest", case.digest, result.digest)
            assertArrayEquals("$case digest", case.digest, NyxBlobReference.sha256(objectBytes))
            assertEquals("$case digest b64url", case.digestB64Url, Base64.getUrlEncoder().withoutPadding().encodeToString(result.digest))
            assertArrayEquals("$case key b64url", case.key, Base64.getUrlDecoder().decode(case.keyB64Url))
            case.objectBytes?.let { assertArrayEquals("$case object", it, objectBytes) }
            case.plaintext?.let { assertArrayEquals("$case plaintext", it, case.content()) }
        }
    }

    @Test
    fun `should derive the fixture's encryption key and commitment`() {
        BlobFixture.positive.forEach { case ->
            val prk = Hkdf.extract(salt = case.salt, ikm = case.key)

            assertArrayEquals("$case K_enc", case.encryptionKey, Hkdf.expand(prk, "nyx-blob-1/enc".toByteArray(Charsets.US_ASCII), 32))
            assertArrayEquals("$case commitment", case.commitment, Hkdf.expand(prk, "nyx-blob-1/commit".toByteArray(Charsets.US_ASCII), 32))
            assertArrayEquals("$case commitment in the header", case.commitment, case.header.copyOfRange(40, 72))
        }
    }

    @Test
    fun `should decrypt every positive vector to its content`() {
        BlobFixture.positive.forEach { case ->
            // Given the object exactly as the fixture's generator produced it
            val objectBytes = NyxBlobReference.encrypt(case.key, case.salt, case.content(), case.paddedSize)

            // When
            val output = ByteArrayOutputStream()
            cipher.decrypt(ByteArrayInputStream(objectBytes), output, case.key, case.size.toLong(), case.paddedSize.toLong(), case.digest)

            // Then
            assertArrayEquals("$case content", case.content(), output.toByteArray())
        }
    }

    @Test
    fun `should reject every negative vector with the error it names`() {
        BlobFixture.negative.forEach { case ->
            // Given
            val base = BlobFixture.positive(case.base)
            val baseObject = NyxBlobReference.encrypt(base.key, base.salt, base.content(), base.paddedSize)
            val objectBytes = BlobFixture.build(case, baseObject)
            assertArrayEquals("$case ops reproduced", case.objectSha256, NyxBlobReference.sha256(objectBytes))

            // When
            val error = assertThrows("$case decrypted", BlobFormatException::class.java) {
                cipher.decrypt(ByteArrayInputStream(objectBytes), ByteArrayOutputStream(), case.key, case.size, case.paddedSize, case.digest)
            }

            // Then
            assertEquals("$case error", case.expectedError, error.reason.code)
            assertEquals("$case chunk", case.expectedChunk, error.chunkIndex)
        }
    }

    private companion object {
        /** Also recorded in `docs/protocols/attachments.md`, "Blob format `nyx-blob-1`"; the organisation gateway pins the same value. */
        const val FIXTURE_SHA256 = "6e5be1715eb7ae2ea295f514fb7e9f3c3aa1655296b725eacc656a4d6fb69b91"
    }
}

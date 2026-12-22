package com.nyx.nyxchat.data.attachments.crypto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.random.Random

/**
 * [BlobVerifier]: the receiver checks of `docs/protocols/attachments.md`, "Blob format `nyx-blob-1`" made as the bytes of a download
 * land, in pieces of any size, and resumed by feeding what an earlier attempt stored.
 *
 * It must agree with [BlobCipher.decrypt] on every shared vector, positive and negative, whatever
 * the pieces the object arrives in.
 */
class BlobVerifierTest {

    private val cipher = BlobCipher()
    private val key = NyxBlobReference.labelled("BlobVerifierTest key")

    /** The ways an object arrives: whole, a byte at a time, cut across the header and the chunks, at random. */
    private val splits: List<Pair<String, (Int) -> List<Int>>> = listOf(
        "whole" to { length -> listOf(length) },
        "bytewise" to { length -> List(minOf(length, 300)) { 1 } + listOfNotNull((length - 300).takeIf { it > 0 }) },
        "across boundaries" to { length -> pieces(length, listOf(71, 2, 65_550, 3, 65_552, 1)) },
        "random" to { length -> pieces(length, List(64) { Random(length + it).nextInt(1, 40_000) }) },
    )

    @Test
    fun `should accept every positive vector whatever the pieces it arrives in`() {
        BlobFixture.positive.forEach { case ->
            val objectBytes = NyxBlobReference.encrypt(case.key, case.salt, case.content(), case.paddedSize)
            splits.forEach { (name, split) ->
                // When
                val verifier = BlobVerifier(case.key, case.size.toLong(), case.paddedSize.toLong(), case.digest)
                feed(verifier, objectBytes, split(objectBytes.size))
                verifier.finish()

                // Then
                assertEquals("$case $name", case.ciphertextSize.toLong(), verifier.received)
            }
        }
    }

    @Test
    fun `should reject every negative vector with the error decrypt names, whatever the pieces`() {
        BlobFixture.negative.forEach { case ->
            // Given
            val base = BlobFixture.positive(case.base)
            val objectBytes = BlobFixture.build(case, NyxBlobReference.encrypt(base.key, base.salt, base.content(), base.paddedSize))

            splits.forEach { (name, split) ->
                // When
                val error = assertThrows("$case $name verified", BlobFormatException::class.java) {
                    val verifier = BlobVerifier(case.key, case.size, case.paddedSize, case.digest)
                    feed(verifier, objectBytes, split(objectBytes.size))
                    verifier.finish()
                }

                // Then
                assertEquals("$case $name error", case.expectedError, error.reason.code)
                assertEquals("$case $name chunk", case.expectedChunk, error.chunkIndex)
            }
        }
    }

    @Test
    fun `should refuse the byte that would pass the object length before taking it`() {
        // Given - a valid object and one more byte
        val sealed = seal(Random(1).nextBytes(70_000))
        val verifier = BlobVerifier(key, 70_000, sealed.paddedSize, sealed.digest)
        verifier.update(sealed.objectBytes, 0, sealed.objectBytes.size)

        // When
        val error = assertThrows(BlobFormatException::class.java) { verifier.update(byteArrayOf(0), 0, 1) }

        // Then - aborted at once, and nothing past the object was counted
        assertEquals(BlobFormatException.Reason.TRAILING_DATA, error.reason)
        assertEquals(sealed.objectBytes.size.toLong(), verifier.received)
    }

    @Test
    fun `should refuse a piece that would pass the object length even when it starts inside it`() {
        // Given
        val sealed = seal(Random(2).nextBytes(10))
        val longer = sealed.objectBytes + ByteArray(5)
        val verifier = BlobVerifier(key, 10, sealed.paddedSize, sealed.digest)

        // When / Then
        val error = assertThrows(BlobFormatException::class.java) { verifier.update(longer, 0, longer.size) }
        assertEquals(BlobFormatException.Reason.TRAILING_DATA, error.reason)
        assertEquals(0L, verifier.received)
    }

    @Test
    fun `should check the header and the commitment before the first chunk arrives`() {
        // Given - the right object under the wrong key
        val sealed = seal(Random(3).nextBytes(100))
        val verifier = BlobVerifier(NyxBlobReference.labelled("another key"), 100, sealed.paddedSize, sealed.digest)

        // When - only the header has landed
        val error = assertThrows(BlobFormatException::class.java) { verifier.update(sealed.objectBytes, 0, NyxBlob.HEADER_SIZE) }

        // Then
        assertEquals(BlobFormatException.Reason.COMMITMENT_MISMATCH, error.reason)
    }

    @Test
    fun `should open each chunk as its last byte lands, before the rest of the object`() {
        // Given - three chunks, the second one tampered with
        val sealed = seal(Random(4).nextBytes(150_000))
        val tampered = sealed.objectBytes.copyOf().also { it[NyxBlob.chunkOffset(1).toInt() + 10] = (it[NyxBlob.chunkOffset(1).toInt() + 10].toInt() xor 1).toByte() }
        val verifier = BlobVerifier(key, 150_000, sealed.paddedSize, sealed.digest)

        // When - the first chunk is complete, then the second
        verifier.update(tampered, 0, NyxBlob.chunkOffset(1).toInt())
        val error = assertThrows(BlobFormatException::class.java) { verifier.update(tampered, NyxBlob.chunkOffset(1).toInt(), NyxBlob.CIPHERTEXT_CHUNK_SIZE) }

        // Then - the failure is the second chunk's, found before the third arrived
        assertEquals(BlobFormatException.Reason.CHUNK_AUTHENTICATION, error.reason)
        assertEquals(1, error.chunkIndex)
    }

    @Test
    fun `should resume from a stored prefix fed to a new verifier`() {
        // Given - an earlier attempt stored part of the object, cut inside a chunk
        val content = Random(5).nextBytes(200_000)
        val sealed = seal(content)
        val cut = 100_003

        // When - a new attempt feeds what is stored, then the rest from the network
        val verifier = BlobVerifier(key, content.size.toLong(), sealed.paddedSize, sealed.digest)
        verifier.update(sealed.objectBytes, 0, cut)
        verifier.update(sealed.objectBytes, cut, sealed.objectBytes.size - cut)
        verifier.finish()

        // Then
        assertEquals(sealed.objectBytes.size.toLong(), verifier.received)
    }

    @Test
    fun `should leave the digest and the padding to the end, as decrypt does`() {
        // Given - every chunk authentic, the descriptor's digest wrong
        val sealed = seal(Random(6).nextBytes(1_000))
        val verifier = BlobVerifier(key, 1_000, sealed.paddedSize, ByteArray(32))

        // When - every byte lands without complaint
        verifier.update(sealed.objectBytes, 0, sealed.objectBytes.size)

        // Then - only the end says so
        assertEquals(BlobFormatException.Reason.DIGEST_MISMATCH, assertThrows(BlobFormatException::class.java) { verifier.finish() }.reason)
    }

    @Test
    fun `should refuse an object that ends short at the end`() {
        // Given
        val sealed = seal(Random(7).nextBytes(1_000))
        val verifier = BlobVerifier(key, 1_000, sealed.paddedSize, sealed.digest)
        verifier.update(sealed.objectBytes, 0, sealed.objectBytes.size - 1)

        // When / Then
        assertEquals(BlobFormatException.Reason.TRUNCATED, assertThrows(BlobFormatException::class.java) { verifier.finish() }.reason)
    }

    @Test
    fun `should refuse non-zero padding at the end`() {
        // Given - content of 1 000 bytes sealed whole, then described as 900, so its last 100 are padding
        val content = ByteArray(1_000) { 7 }
        val sealed = seal(content)
        val verifier = BlobVerifier(key, 900, sealed.paddedSize, sealed.digest)
        verifier.update(sealed.objectBytes, 0, sealed.objectBytes.size)

        // When / Then
        assertEquals(BlobFormatException.Reason.NON_ZERO_PADDING, assertThrows(BlobFormatException::class.java) { verifier.finish() }.reason)
    }

    @Test
    fun `should stay failed once a check failed`() {
        // Given
        val sealed = seal(Random(8).nextBytes(100))
        val verifier = BlobVerifier(NyxBlobReference.labelled("another key"), 100, sealed.paddedSize, sealed.digest)
        assertThrows(BlobFormatException::class.java) { verifier.update(sealed.objectBytes, 0, sealed.objectBytes.size) }

        // When / Then - nothing it is handed later can make it pass
        assertThrows(BlobFormatException::class.java) { verifier.update(ByteArray(1), 0, 1) }
        assertThrows(BlobFormatException::class.java) { verifier.finish() }
    }

    @Test
    fun `should refuse descriptor values the format cannot hold`() {
        assertEquals(BlobFormatException.Reason.INVALID_PARAMETERS, assertThrows(BlobFormatException::class.java) { BlobVerifier(key, 2, 1, ByteArray(32)) }.reason)
        assertEquals(BlobFormatException.Reason.INVALID_PARAMETERS, assertThrows(BlobFormatException::class.java) { BlobVerifier(ByteArray(31), 1, 1, ByteArray(32)) }.reason)
        assertEquals(BlobFormatException.Reason.INVALID_PARAMETERS, assertThrows(BlobFormatException::class.java) { BlobVerifier(key, 1, 1, ByteArray(31)) }.reason)
        assertEquals(
            BlobFormatException.Reason.INVALID_PARAMETERS,
            assertThrows(BlobFormatException::class.java) { BlobVerifier(key, 0, NyxBlob.MAX_PADDED_SIZE + 1, ByteArray(32)) }.reason,
        )
    }

    @Test
    fun `should agree with decrypt on the content it vouches for`() {
        // Given
        val content = Random(9).nextBytes(131_073)
        val sealed = seal(content)

        // When
        val verifier = BlobVerifier(key, content.size.toLong(), sealed.paddedSize, sealed.digest)
        feed(verifier, sealed.objectBytes, pieces(sealed.objectBytes.size, listOf(1_000, 70_000)))
        verifier.finish()
        val decrypted = ByteArrayOutputStream()
        cipher.decrypt(ByteArrayInputStream(sealed.objectBytes), decrypted, key, content.size.toLong(), sealed.paddedSize, sealed.digest)

        // Then
        assertArrayEquals(content, decrypted.toByteArray())
    }

    private class Sealed(val objectBytes: ByteArray, val paddedSize: Long, val digest: ByteArray)

    private fun seal(content: ByteArray): Sealed {
        val output = ByteArrayOutputStream()
        val result = cipher.encrypt(ByteArrayInputStream(content), output, key, content.size.toLong())
        return Sealed(output.toByteArray(), result.paddedSize, result.digest)
    }

    private fun feed(verifier: BlobVerifier, bytes: ByteArray, sizes: List<Int>) {
        var offset = 0
        for (size in sizes) {
            val length = minOf(size, bytes.size - offset)
            if (length <= 0) break
            verifier.update(bytes, offset, length)
            offset += length
        }
        if (offset < bytes.size) verifier.update(bytes, offset, bytes.size - offset)
    }

    private companion object {
        /** [sizes] in turn, repeated, until [length] bytes are covered. */
        fun pieces(length: Int, sizes: List<Int>): List<Int> {
            val out = mutableListOf<Int>()
            var covered = 0
            var index = 0
            while (covered < length) {
                val size = minOf(sizes[index % sizes.size], length - covered)
                out += size
                covered += size
                index++
            }
            return out
        }
    }
}

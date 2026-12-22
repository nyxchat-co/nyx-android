package com.nyx.nyxchat.data.attachments.crypto

import com.nyx.nyxchat.data.attachments.crypto.BlobFormatException.Reason
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.FilterInputStream
import java.io.InputStream
import kotlin.random.Random

/**
 * Unit tests for [BlobCipher]: round trips across the chunk boundaries, random access, and every
 * way an object can be tampered with (`docs/protocols/attachments.md`, "Blob format `nyx-blob-1`").
 *
 * The tamper cases each hand the receiver a descriptor that matches the tampered object wherever
 * that is possible (its digest, and its sizes where the case changes the length), so exactly one
 * check can fail and the test names it. The objects a host could never build (chunks sealed
 * under the wrong final flag, non-zero padding) come from [NyxBlobReference].
 */
class BlobCipherTest {

    private val cipher = BlobCipher()
    private val key = NyxBlobReference.labelled("BlobCipherTest key")
    private val salt = NyxBlobReference.labelled("BlobCipherTest salt")

    // round trips

    @Test
    fun `should round trip every size across the chunk boundaries`() {
        listOf(0, 1, 65_535, 65_536, 65_537, 131_072, 3 * 1_048_576 + 17).forEach { size ->
            // Given
            val content = Random(size).nextBytes(size)

            // When
            val sealed = encrypt(content)
            val opened = decrypt(sealed.objectBytes, content.size.toLong(), sealed.paddedSize, sealed.digest)

            // Then
            assertArrayEquals("size $size", content, opened)
            assertEquals("size $size", NyxBlob.ciphertextSize(BlobBuckets.pad(size.toLong())), sealed.objectBytes.size.toLong())
        }
    }

    @Test
    fun `should pad to the size class of the size when no padded size is given`() {
        // Given
        val content = Random(1).nextBytes(482_113)

        // When
        val output = ByteArrayOutputStream()
        val result = cipher.encrypt(ByteArrayInputStream(content), output, key, content.size.toLong())

        // Then
        assertEquals(524_288L, result.paddedSize)
        // 72 + 524 288 + 16 per chunk, eight chunks
        assertEquals(524_488L, result.ciphertextSize)
        assertEquals(524_488, output.size())
        assertEquals(482_113L, result.size)
    }

    @Test
    fun `should seal an empty content as one empty final chunk`() {
        // When a padded size of 0, which a receiver accepts although a sender now pads to 64 KiB at least
        val sealed = encrypt(ByteArray(0), paddedSize = 0)

        // Then the object is the header and one bare 16-byte tag
        assertEquals(88, sealed.objectBytes.size)
        assertArrayEquals(ByteArray(0), decrypt(sealed.objectBytes, 0, 0, sealed.digest))
    }

    @Test
    fun `should seal an empty content padded to the floor as one chunk of 64 KiB`() {
        // When
        val sealed = encrypt(ByteArray(0))

        // Then the smallest object a sender makes
        assertEquals(65_536L, sealed.paddedSize)
        assertEquals(65_624, sealed.objectBytes.size)
        assertArrayEquals(ByteArray(0), decrypt(sealed.objectBytes, 0, sealed.paddedSize, sealed.digest))
    }

    @Test
    fun `should add no empty chunk when the padded size is a multiple of 64 KiB`() {
        // When
        val sealed = encrypt(Random(2).nextBytes(131_072), paddedSize = 131_072)

        // Then two full chunks and nothing after them
        assertEquals(2, NyxBlob.chunkCount(131_072))
        assertEquals(72 + 2 * 65_552, sealed.objectBytes.size)
    }

    @Test
    fun `should produce exactly the reference object for random sizes and paddings`() {
        val random = Random(4_5_3)
        repeat(40) {
            // Given
            val size = random.nextInt(0, 300_000)
            val paddedSize = size + random.nextInt(0, 140_000)
            val content = random.nextBytes(size)

            // When
            val sealed = encrypt(content, paddedSize = paddedSize.toLong())

            // Then
            assertArrayEquals("size $size padded $paddedSize", NyxBlobReference.encrypt(key, salt, content, paddedSize), sealed.objectBytes)
            assertArrayEquals(content, decrypt(sealed.objectBytes, size.toLong(), paddedSize.toLong(), sealed.digest))
        }
    }

    @Test
    fun `should hold the organisation image size class whatever the content size`() {
        // Given
        val content = Random(5).nextBytes(700_001)

        // When
        val sealed = encrypt(content, paddedSize = 2_097_152)

        // Then every organisation image is one length on the wire
        assertEquals(72 + 2_097_152 + 16 * 32, sealed.objectBytes.size)
        assertArrayEquals(content, decrypt(sealed.objectBytes, content.size.toLong(), 2_097_152, sealed.digest))
    }

    @Test
    fun `should use a fresh salt for every encryption under the same key`() {
        // Given
        val content = Random(6).nextBytes(1_000)

        // When
        val first = ByteArrayOutputStream().also { cipher.encrypt(ByteArrayInputStream(content), it, key, 1_000) }.toByteArray()
        val second = ByteArrayOutputStream().also { cipher.encrypt(ByteArrayInputStream(content), it, key, 1_000) }.toByteArray()

        // Then the salts, and so the commitments and ciphertexts, differ
        assertFalse(first.copyOfRange(8, 40).contentEquals(second.copyOfRange(8, 40)))
        assertFalse(first.contentEquals(second))
    }

    @Test
    fun `should mint a fresh 32-byte key every time`() {
        val first = cipher.newKey()
        val second = cipher.newKey()

        assertEquals(32, first.size)
        assertEquals(32, second.size)
        assertFalse(first.contentEquals(second))
    }

    @Test
    fun `should decrypt a stream that hands over one byte at a time`() {
        // Given
        val content = Random(7).nextBytes(70_000)
        val sealed = encrypt(content)

        // When
        val output = ByteArrayOutputStream()
        cipher.decrypt(OneByteAtATime(ByteArrayInputStream(sealed.objectBytes)), output, key, 70_000, sealed.paddedSize, sealed.digest)

        // Then
        assertArrayEquals(content, output.toByteArray())
    }

    // encrypting: the declared size is enforced

    @Test
    fun `should refuse content shorter than the declared size`() {
        assertThrows(ContentSizeMismatchException::class.java) {
            cipher.encryptWithSalt(ByteArrayInputStream(ByteArray(99)), ByteArrayOutputStream(), key, 100, 128, salt)
        }
    }

    @Test
    fun `should refuse content longer than the declared size`() {
        assertThrows(ContentSizeMismatchException::class.java) {
            cipher.encryptWithSalt(ByteArrayInputStream(ByteArray(101)), ByteArrayOutputStream(), key, 100, 128, salt)
        }
        assertThrows(ContentSizeMismatchException::class.java) {
            cipher.encryptWithSalt(ByteArrayInputStream(ByteArray(1)), ByteArrayOutputStream(), key, 0, 0, salt)
        }
    }

    @Test
    fun `should refuse sizes and keys the format cannot hold when encrypting`() {
        val empty = { ByteArrayInputStream(ByteArray(0)) }
        assertThrows(IllegalArgumentException::class.java) { cipher.encrypt(empty(), ByteArrayOutputStream(), key, 10, 9) }
        assertThrows(IllegalArgumentException::class.java) { cipher.encrypt(empty(), ByteArrayOutputStream(), key, 0, 104_857_601) }
        assertThrows(IllegalArgumentException::class.java) { cipher.encrypt(empty(), ByteArrayOutputStream(), key, -1, 0) }
        assertThrows(IllegalArgumentException::class.java) { cipher.encrypt(empty(), ByteArrayOutputStream(), key.copyOf(31), 0, 0) }
        assertThrows(IllegalArgumentException::class.java) { cipher.encryptWithSalt(empty(), ByteArrayOutputStream(), key, 0, 0, salt.copyOf(16)) }
    }

    // random access

    @Test
    fun `should decrypt a middle chunk on its own`() {
        // Given a five-chunk object
        val content = Random(8).nextBytes(300_000)
        val sealed = encrypt(content)
        val reader = cipher.openChunkReader(BlobRandomAccess.of(sealed.objectBytes), key, 300_000, sealed.paddedSize)

        // When
        val middle = reader.readChunk(2)

        // Then
        assertEquals(5, reader.chunkCount)
        assertArrayEquals(content.copyOfRange(131_072, 196_608), middle)
        assertEquals(3, reader.chunkIndexOf(200_000))
        assertEquals(0, reader.chunkIndexOf(65_535))
        assertEquals(1, reader.chunkIndexOf(65_536))
    }

    @Test
    fun `should give the same bytes by random access as by sequential decryption`() {
        // Given content that ends inside chunk 1 and padding that runs on through chunk 3
        val content = Random(9).nextBytes(100_000)
        val sealed = encrypt(content, paddedSize = 250_000)
        val reader = cipher.openChunkReader(BlobRandomAccess.of(sealed.objectBytes), key, 100_000, 250_000)

        // When the chunks are read out of order
        val chunks = listOf(3, 0, 2, 1).associateWith { reader.readChunk(it) }

        // Then content only, cut at size, with nothing for the padding-only chunks
        assertArrayEquals(content.copyOfRange(0, 65_536), chunks.getValue(0))
        assertArrayEquals(content.copyOfRange(65_536, 100_000), chunks.getValue(1))
        assertEquals(0, chunks.getValue(2).size)
        assertEquals(0, chunks.getValue(3).size)
        val joined = (0..3).fold(ByteArray(0)) { acc, index -> acc + chunks.getValue(index) }
        assertArrayEquals(decrypt(sealed.objectBytes, 100_000, 250_000, sealed.digest), joined)
    }

    @Test
    fun `should refuse a tampered chunk by random access and still open the others`() {
        // Given chunk 2 with one ciphertext bit flipped
        val sealed = encrypt(Random(10).nextBytes(300_000))
        val tampered = sealed.objectBytes.flipBit(72 + 2 * 65_552 + 1_000)
        val reader = cipher.openChunkReader(BlobRandomAccess.of(tampered), key, 300_000, sealed.paddedSize)

        // When / Then
        val error = assertThrows(BlobFormatException::class.java) { reader.readChunk(2) }
        assertEquals(Reason.CHUNK_AUTHENTICATION, error.reason)
        assertEquals(2, error.chunkIndex)
        assertEquals(65_536, reader.readChunk(1).size)
    }

    @Test
    fun `should check the header and the commitment when a reader opens`() {
        // Given
        val sealed = encrypt(Random(11).nextBytes(1_000))
        val otherKey = NyxBlobReference.labelled("another key")

        // When / Then
        val wrongKey = assertThrows(BlobFormatException::class.java) {
            cipher.openChunkReader(BlobRandomAccess.of(sealed.objectBytes), otherKey, 1_000, sealed.paddedSize)
        }
        assertEquals(Reason.COMMITMENT_MISMATCH, wrongKey.reason)

        val badVersion = assertThrows(BlobFormatException::class.java) {
            cipher.openChunkReader(BlobRandomAccess.of(sealed.objectBytes.withByte(4, 0x02)), key, 1_000, sealed.paddedSize)
        }
        assertEquals(Reason.UNSUPPORTED_VERSION, badVersion.reason)
    }

    @Test
    fun `should read the chunks already downloaded and report the rest as not there yet`() {
        // Given only the header and chunk 0 of a two-chunk object, as during a download
        val sealed = encrypt(Random(12).nextBytes(70_000))
        val partial = sealed.objectBytes.copyOf(72 + 65_552)
        val reader = cipher.openChunkReader(BlobRandomAccess.of(partial), key, 70_000, sealed.paddedSize)

        // When / Then
        assertEquals(65_536, reader.readChunk(0).size)
        assertThrows(EOFException::class.java) { reader.readChunk(1) }
    }

    @Test
    fun `should refuse a chunk index outside the object`() {
        val sealed = encrypt(Random(13).nextBytes(10))
        val reader = cipher.openChunkReader(BlobRandomAccess.of(sealed.objectBytes), key, 10, sealed.paddedSize)

        assertThrows(IndexOutOfBoundsException::class.java) { reader.readChunk(1) }
        assertThrows(IndexOutOfBoundsException::class.java) { reader.readChunk(-1) }
        assertThrows(IllegalArgumentException::class.java) { reader.chunkIndexOf(10) }
    }

    // tampering: the header

    @Test
    fun `should name the header field behind every flipped header byte`() {
        // Given
        val sealed = encrypt(Random(14).nextBytes(1_000))

        for (offset in 0 until 72) {
            // When one bit of this header byte is flipped, with a digest that matches the result
            val tampered = sealed.objectBytes.flipBit(offset)
            val error = decryptFailure(tampered, 1_000, sealed.paddedSize, NyxBlobReference.sha256(tampered))

            // Then
            val expected = when (offset) {
                in 0..3 -> Reason.BAD_MAGIC
                4 -> Reason.UNSUPPORTED_VERSION
                5 -> Reason.UNSUPPORTED_CHUNK_SIZE
                6, 7 -> Reason.RESERVED_NOT_ZERO
                else -> Reason.COMMITMENT_MISMATCH // 8-39 the salt, 40-71 the commitment
            }
            assertEquals("header byte $offset", expected, error.reason)
        }
    }

    @Test
    fun `should refuse the right object opened with the wrong key`() {
        // Given
        val sealed = encrypt(Random(15).nextBytes(1_000))

        // When
        val error = decryptFailure(sealed.objectBytes, 1_000, sealed.paddedSize, sealed.digest, NyxBlobReference.labelled("wrong key"))

        // Then the commitment refuses it before any chunk is opened
        assertEquals(Reason.COMMITMENT_MISMATCH, error.reason)
    }

    @Test
    fun `should write no plaintext when the header fails`() {
        // Given
        val sealed = encrypt(Random(16).nextBytes(1_000))
        val output = ByteArrayOutputStream()

        // When
        assertThrows(BlobFormatException::class.java) {
            cipher.decrypt(ByteArrayInputStream(sealed.objectBytes.flipBit(50)), output, key, 1_000, sealed.paddedSize, sealed.digest)
        }

        // Then
        assertEquals(0, output.size())
    }

    // tampering: the length

    @Test
    fun `should refuse a truncated last chunk`() {
        // Given
        val sealed = encrypt(Random(17).nextBytes(70_000))

        // When / Then the length check catches it while the descriptor still says ct_size
        val error = decryptFailure(sealed.objectBytes.copyOf(sealed.objectBytes.size - 1), 70_000, sealed.paddedSize, sealed.digest)
        assertEquals(Reason.TRUNCATED, error.reason)
    }

    @Test
    fun `should refuse a truncated last chunk even when the descriptor matches its length`() {
        // Given a descriptor whose padded size and digest describe the shortened object
        val sealed = encrypt(Random(18).nextBytes(70_000))
        val shortened = sealed.objectBytes.copyOf(sealed.objectBytes.size - 1)

        // When
        val error = decryptFailure(shortened, 70_000, sealed.paddedSize - 1, NyxBlobReference.sha256(shortened))

        // Then the last chunk's tag no longer checks out
        assertEquals(Reason.CHUNK_AUTHENTICATION, error.reason)
        assertEquals(1, error.chunkIndex)
    }

    @Test
    fun `should refuse an object cut short inside the header`() {
        val sealed = encrypt(ByteArray(0))

        assertEquals(Reason.TRUNCATED, decryptFailure(ByteArray(0), 0, 0, sealed.digest).reason)
        assertEquals(Reason.TRUNCATED, decryptFailure(sealed.objectBytes.copyOf(71), 0, 0, sealed.digest).reason)
        assertEquals(Reason.TRUNCATED, decryptFailure(sealed.objectBytes.copyOf(72), 0, 0, sealed.digest).reason)
    }

    @Test
    fun `should refuse extra trailing bytes`() {
        // Given
        val sealed = encrypt(Random(19).nextBytes(1_000))

        // When
        val error = decryptFailure(sealed.objectBytes + byteArrayOf(0), 1_000, sealed.paddedSize, sealed.digest)

        // Then
        assertEquals(Reason.TRAILING_DATA, error.reason)
    }

    @Test
    fun `should stop reading one byte past the object length`() {
        // Given an object followed by an endless stream
        val sealed = encrypt(Random(20).nextBytes(1_000))
        val stream = CountingStream(EndlessAfter(sealed.objectBytes))

        // When
        val error = assertThrows(BlobFormatException::class.java) {
            cipher.decrypt(stream, ByteArrayOutputStream(), key, 1_000, sealed.paddedSize, sealed.digest)
        }

        // Then it read at most one byte beyond ct_size before refusing
        assertEquals(Reason.TRAILING_DATA, error.reason)
        assertTrue(stream.count <= sealed.objectBytes.size + 1)
    }

    // tampering: the chunks

    @Test
    fun `should refuse reordered chunks`() {
        // Given chunks 0 and 1 swapped
        val sealed = encrypt(Random(21).nextBytes(200_000))
        val swapped = sealed.objectBytes.swapChunks(0, 1)

        // When the descriptor's digest still names the original
        val withOriginalDigest = decryptFailure(swapped, 200_000, sealed.paddedSize, sealed.digest)
        // and when a hostile sender's digest names the swapped object
        val withMatchingDigest = decryptFailure(swapped, 200_000, sealed.paddedSize, NyxBlobReference.sha256(swapped))

        // Then chunk 0 fails first either way
        listOf(withOriginalDigest, withMatchingDigest).forEach {
            assertEquals(Reason.CHUNK_AUTHENTICATION, it.reason)
            assertEquals(0, it.chunkIndex)
        }
    }

    @Test
    fun `should refuse a duplicated chunk`() {
        // Given chunk 1 replaced by a copy of chunk 0
        val sealed = encrypt(Random(22).nextBytes(200_000))
        val duplicated = sealed.objectBytes.copyOf().also { sealed.objectBytes.copyInto(it, 72 + 65_552, 72, 72 + 65_552) }

        // When
        val error = decryptFailure(duplicated, 200_000, sealed.paddedSize, NyxBlobReference.sha256(duplicated))

        // Then
        assertEquals(Reason.CHUNK_AUTHENTICATION, error.reason)
        assertEquals(1, error.chunkIndex)
    }

    @Test
    fun `should refuse the final flag on a chunk that is not the last`() {
        // Given a two-chunk object whose first chunk was sealed as final
        val content = Random(23).nextBytes(70_000)
        val paddedSize = BlobBuckets.pad(70_000).toInt()
        val crafted = NyxBlobReference.encrypt(key, salt, content, paddedSize, finalFlags = listOf(1, 1))

        // When
        val error = decryptFailure(crafted, 70_000, paddedSize.toLong(), NyxBlobReference.sha256(crafted))

        // Then
        assertEquals(Reason.CHUNK_AUTHENTICATION, error.reason)
        assertEquals(0, error.chunkIndex)
    }

    @Test
    fun `should refuse a last chunk sealed without the final flag`() {
        // Given
        val content = Random(24).nextBytes(70_000)
        val paddedSize = BlobBuckets.pad(70_000).toInt()
        val crafted = NyxBlobReference.encrypt(key, salt, content, paddedSize, finalFlags = listOf(0, 0))

        // When
        val error = decryptFailure(crafted, 70_000, paddedSize.toLong(), NyxBlobReference.sha256(crafted))

        // Then
        assertEquals(Reason.CHUNK_AUTHENTICATION, error.reason)
        assertEquals(1, error.chunkIndex)
    }

    @Test
    fun `should refuse a dropped final chunk even when the descriptor matches its length`() {
        // Given a four-chunk object without its last chunk, and a descriptor that fits three
        val sealed = encrypt(Random(25).nextBytes(200_000))
        val dropped = sealed.objectBytes.copyOf(72 + 3 * 65_552)

        // When
        val error = decryptFailure(dropped, 196_608, 196_608, NyxBlobReference.sha256(dropped))

        // Then chunk 2 was sealed as an ordinary chunk and does not open as the final one
        assertEquals(Reason.CHUNK_AUTHENTICATION, error.reason)
        assertEquals(2, error.chunkIndex)
    }

    @Test
    fun `should refuse a flipped tag bit`() {
        val sealed = encrypt(Random(26).nextBytes(1_000))
        val tampered = sealed.objectBytes.flipBit(sealed.objectBytes.size - 1)

        val error = decryptFailure(tampered, 1_000, sealed.paddedSize, NyxBlobReference.sha256(tampered))

        assertEquals(Reason.CHUNK_AUTHENTICATION, error.reason)
        assertEquals(0, error.chunkIndex)
    }

    @Test
    fun `should keep the plaintext of the chunks verified before a later chunk fails`() {
        // Given chunk 1 of two tampered
        val content = Random(27).nextBytes(70_000)
        val sealed = encrypt(content)
        val tampered = sealed.objectBytes.flipBit(72 + 65_552 + 10)
        val output = ByteArrayOutputStream()

        // When
        assertThrows(BlobFormatException::class.java) {
            cipher.decrypt(ByteArrayInputStream(tampered), output, key, 70_000, sealed.paddedSize, sealed.digest)
        }

        // Then only chunk 0, which verified, was written: streaming playback may show it
        assertArrayEquals(content.copyOf(65_536), output.toByteArray())
    }

    // tampering: padding and digest

    @Test
    fun `should refuse a non-zero byte anywhere in the padding`() {
        // Given content of 1 000 bytes padded to 140 000, which spans three chunks
        val content = Random(28).nextBytes(1_000)
        listOf(1_000, 65_535, 65_536, 139_999).forEach { offset ->
            // When a sender holding the key seals one padding byte as 0x01, with a matching digest
            val crafted = NyxBlobReference.encrypt(key, salt, content, 140_000, plaintextPatch = offset to 0x01)
            val error = decryptFailure(crafted, 1_000, 140_000, NyxBlobReference.sha256(crafted))

            // Then
            assertEquals("padding byte $offset", Reason.NON_ZERO_PADDING, error.reason)
        }
    }

    @Test
    fun `should accept a content byte that only looks like padding`() {
        // Given the last content byte set to 0x01, with padding after it zero
        val content = Random(29).nextBytes(1_000).also { it[999] = 0x01 }
        val sealed = encrypt(content, paddedSize = 1_024)

        // When / Then
        assertArrayEquals(content, decrypt(sealed.objectBytes, 1_000, 1_024, sealed.digest))
    }

    @Test
    fun `should refuse a wrong digest`() {
        // Given
        val sealed = encrypt(Random(30).nextBytes(1_000))
        val wrongDigest = sealed.digest.copyOf().also { it[31] = (it[31].toInt() xor 0x80).toByte() }

        // When
        val error = decryptFailure(sealed.objectBytes, 1_000, sealed.paddedSize, wrongDigest)

        // Then
        assertEquals(Reason.DIGEST_MISMATCH, error.reason)
    }

    @Test
    fun `should check the digest before the padding`() {
        // Given non-zero padding and a digest that names the honest object, so both checks fail
        val content = Random(31).nextBytes(1_000)
        val honest = NyxBlobReference.encrypt(key, salt, content, 1_024)
        val crafted = NyxBlobReference.encrypt(key, salt, content, 1_024, plaintextPatch = 1_023 to 0x01)

        // When
        val error = decryptFailure(crafted, 1_000, 1_024, NyxBlobReference.sha256(honest))

        // Then the order of the attachments protocol decides: step 4 before step 5
        assertEquals(Reason.DIGEST_MISMATCH, error.reason)
    }

    @Test
    fun `should refuse descriptor values the format cannot hold before reading`() {
        val sealed = encrypt(Random(32).nextBytes(1_000))

        listOf(
            decryptFailure(sealed.objectBytes, 1_025, 1_024, sealed.digest),
            decryptFailure(sealed.objectBytes, -1, 1_024, sealed.digest),
            decryptFailure(sealed.objectBytes, 1_000, 104_857_601, sealed.digest),
            decryptFailure(sealed.objectBytes, 1_000, 1_024, sealed.digest.copyOf(31)),
            decryptFailure(sealed.objectBytes, 1_000, 1_024, sealed.digest, key.copyOf(16)),
        ).forEach { assertEquals(Reason.INVALID_PARAMETERS, it.reason) }
    }

    private class Sealed(val objectBytes: ByteArray, val paddedSize: Long, val digest: ByteArray)

    private fun encrypt(content: ByteArray, paddedSize: Long = BlobBuckets.pad(content.size.toLong())): Sealed {
        val output = ByteArrayOutputStream()
        val result = cipher.encryptWithSalt(ByteArrayInputStream(content), output, key, content.size.toLong(), paddedSize, salt)
        val objectBytes = output.toByteArray()
        assertArrayEquals(NyxBlobReference.sha256(objectBytes), result.digest)
        return Sealed(objectBytes, paddedSize, result.digest)
    }

    private fun decrypt(objectBytes: ByteArray, size: Long, paddedSize: Long, digest: ByteArray): ByteArray {
        val output = ByteArrayOutputStream()
        cipher.decrypt(ByteArrayInputStream(objectBytes), output, key, size, paddedSize, digest)
        return output.toByteArray()
    }

    private fun decryptFailure(
        objectBytes: ByteArray,
        size: Long,
        paddedSize: Long,
        digest: ByteArray,
        withKey: ByteArray = key,
    ): BlobFormatException = assertThrows(BlobFormatException::class.java) {
        cipher.decrypt(ByteArrayInputStream(objectBytes), ByteArrayOutputStream(), withKey, size, paddedSize, digest)
    }

    private fun ByteArray.flipBit(offset: Int): ByteArray = copyOf().also { it[offset] = (it[offset].toInt() xor 0x01).toByte() }

    private fun ByteArray.withByte(offset: Int, value: Int): ByteArray = copyOf().also { it[offset] = value.toByte() }

    private fun ByteArray.swapChunks(first: Int, second: Int): ByteArray {
        val full = 65_552
        val a = 72 + first * full
        val b = 72 + second * full
        return copyOf().also {
            copyInto(it, a, b, b + full)
            copyInto(it, b, a, a + full)
        }
    }

    private class OneByteAtATime(input: InputStream) : FilterInputStream(input) {
        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, minOf(len, 1))
    }

    private class CountingStream(input: InputStream) : FilterInputStream(input) {
        var count = 0L

        override fun read(): Int = super.read().also { if (it >= 0) count++ }

        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) count += it }
    }

    /** [prefix], then zero bytes for ever. */
    private class EndlessAfter(private val prefix: ByteArray) : InputStream() {
        private var position = 0

        override fun read(): Int = if (position < prefix.size) prefix[position++].toInt() and 0xFF else 0
    }
}

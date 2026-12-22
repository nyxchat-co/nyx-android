package com.nyx.nyxchat.data.backup

import com.google.crypto.tink.subtle.AesGcmHkdfStreaming
import com.google.crypto.tink.subtle.Hkdf
import com.nyx.nyxchat.domain.backup.BackupKeySource
import com.nyx.nyxchat.domain.crypto.Argon2Params
import java.io.InputStream
import java.io.OutputStream
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** The header's key-check tag did not match: the key is wrong, or the header was changed. */
internal class ArchiveAuthException(cause: Throwable?) : Exception("Archive did not authenticate", cause)

/** The decrypting side of an opened archive: its [header] and the plaintext [stream]. */
internal class OpenedArchive(val header: ArchiveHeader, val stream: InputStream)

/**
 * The key seam of the archive: turns a [BackupKeySource] into the 32-byte AES-GCM-HKDF key and
 * wraps a stream with Tink's streaming AEAD (1 MiB segments, header as associated data).
 *
 * Passphrase mode derives with Argon2id in Navia: an archive is written with 64 MiB on a low-RAM device and 128 MiB otherwise, and every device reads up to 128 MiB.
 * Session mode takes the 32 bytes the pairing agreed on. Every key array made here is zeroed in
 * `finally`. Tink keeps its own copy of the key inside the primitive for as long as the stream is
 * open, which cannot be wiped from here.
 */
internal class BackupCrypto(
    private val navia: BackupNaviaStore,
    private val lowRam: () -> Boolean,
    private val random: SecureRandom,
) {
    /** The Argon2id cost a new passphrase archive is written with. */
    fun passphraseParams(): Argon2Params = Argon2Params(
        memoryKib = if (lowRam()) LOW_RAM_MEMORY_KIB else MEMORY_KIB,
        iterations = ITERATIONS,
        parallelism = PARALLELISM,
    )

    fun newHeader(source: BackupKeySource): ArchiveHeader {
        val salt = ByteArray(ArchiveHeader.SALT_BYTES).also(random::nextBytes)
        val id = ByteArray(ArchiveHeader.ID_BYTES).also(random::nextBytes)
        return when (source) {
            is BackupKeySource.Passphrase -> ArchiveHeader(ArchiveHeader.FORMAT, ArchiveHeader.MODE_PASSPHRASE, salt, passphraseParams(), id)
            is BackupKeySource.Session -> ArchiveHeader(ArchiveHeader.FORMAT, ArchiveHeader.MODE_SESSION, salt, Argon2Params(0, 0, 0), id)
        }
    }

    /**
     * Writes a new header to [out] and returns the encrypting stream that follows it.
     * Closing the returned stream writes the last segment and closes [out].
     */
    suspend fun encryptingStream(out: OutputStream, source: BackupKeySource): OutputStream {
        val header = newHeader(source)
        return withKey(source, header) { key ->
            val signed = header.withTag(keyCheck(key, header.unsignedBytes()))
            val headerBytes = signed.toBytes()
            // Our header goes first; Tink's own stream header follows it as the stream is opened.
            out.write(headerBytes)
            streaming(key).newEncryptingStream(out, headerBytes)
        }
    }

    /**
     * Reads the header from [input], checks its key-check tag, and opens the decrypting stream.
     *
     * @throws ArchiveCorruptException for a damaged header or one of the wrong mode for [source]
     * @throws ArchiveTooNewException for a format newer than this reader
     * @throws ArchiveAuthException when the tag does not match: the key is wrong or the header changed
     * @throws IOException when [input] fails
     */
    suspend fun decryptingStream(input: InputStream, source: BackupKeySource): OpenedArchive {
        val (header, headerBytes) = ArchiveHeader.read(input)
        val expectedMode = if (source is BackupKeySource.Passphrase) ArchiveHeader.MODE_PASSPHRASE else ArchiveHeader.MODE_SESSION
        if (header.mode != expectedMode) throw ArchiveCorruptException("Archive was written for another key source")
        val stream = withKey(source, header) { key ->
            val expected = keyCheck(key, headerBytes.copyOf(ArchiveHeader.UNSIGNED_SIZE))
            if (!java.security.MessageDigest.isEqual(expected, header.tag)) throw ArchiveAuthException(null)
            try {
                streaming(key).newDecryptingStream(input, headerBytes)
            } catch (e: GeneralSecurityException) {
                throw ArchiveCorruptException("Stream head is damaged", e)
            }
        }
        return OpenedArchive(header, stream)
    }

    private fun keyCheck(key: ByteArray, unsignedHeader: ByteArray): ByteArray {
        var checkKey: ByteArray? = null
        try {
            checkKey = Hkdf.computeHkdf(HKDF_ALGORITHM, key, ByteArray(0), KEY_CHECK_INFO, KEY_BYTES)
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(checkKey, "HmacSHA256"))
            return mac.doFinal(unsignedHeader)
        } finally {
            checkKey?.fill(0)
        }
    }

    /** Runs [block] with the derived key and zeroes the key afterwards. */
    private suspend fun <T> withKey(source: BackupKeySource, header: ArchiveHeader, block: (ByteArray) -> T): T {
        var key: ByteArray? = null
        try {
            key = when (source) {
                is BackupKeySource.Passphrase -> navia.deriveBackupKey(source.passphrase, header.salt, header.argon2)
                is BackupKeySource.Session -> source.key.copyOf()
            }
            require(key.size == KEY_BYTES) { "Archive key must be $KEY_BYTES bytes" }
            return block(key)
        } finally {
            key?.fill(0)
        }
    }

    private fun streaming(key: ByteArray) = AesGcmHkdfStreaming(key, HKDF_ALGORITHM, KEY_BYTES, SEGMENT_BYTES, 0)

    companion object {
        const val KEY_BYTES = 32
        private val KEY_CHECK_INFO = "nyxa1 key-check".toByteArray(Charsets.US_ASCII)
        const val SEGMENT_BYTES = 1024 * 1024
        const val HKDF_ALGORITHM = "HmacSha256"
        const val MEMORY_KIB = 128 * 1024
        const val LOW_RAM_MEMORY_KIB = 64 * 1024
        const val ITERATIONS = 3
        const val PARALLELISM = 1
    }
}

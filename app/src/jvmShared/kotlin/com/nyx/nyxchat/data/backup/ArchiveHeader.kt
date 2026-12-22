package com.nyx.nyxchat.data.backup

import com.nyx.nyxchat.domain.crypto.Argon2Params
import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream

/** An archive that cannot be read: damaged, cut short, or not one of ours. */
internal class ArchiveCorruptException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** An archive written by a newer Nyx than this reader. */
internal class ArchiveTooNewException(message: String) : Exception(message)

/**
 * The plaintext head of an archive, and the associated data of every AEAD segment after it, so a
 * changed byte anywhere in it fails the first segment.
 *
 * Layout, 86 bytes: `NYXARCH1`, format u8, mode u8, salt 16, m_kib u32, t u32, p u32, archive id 16,
 * key-check tag 32 (integers big-endian). The Argon2 parameters are zero in session mode. The tag is
 * `HMAC(HKDF(key, "nyxa1 key-check"), every byte before it)`, checked before the stream opens, so a
 * wrong key is told apart from a damaged first segment.
 */
internal class ArchiveHeader(
    val format: Int,
    val mode: Int,
    val salt: ByteArray,
    val argon2: Argon2Params,
    val archiveId: ByteArray,
    val tag: ByteArray = ByteArray(TAG_BYTES),
) {
    init {
        require(salt.size == SALT_BYTES && archiveId.size == ID_BYTES && tag.size == TAG_BYTES)
    }

    /** The header with [tag] set. */
    fun withTag(tag: ByteArray) = ArchiveHeader(format, mode, salt, argon2, archiveId, tag)

    /** The exact bytes written to the stream, and the AAD. */
    fun toBytes(): ByteArray = unsignedBytes() + tag

    /** Every byte the tag covers. */
    fun unsignedBytes(): ByteArray {
        val out = java.io.ByteArrayOutputStream(SIZE)
        val data = java.io.DataOutputStream(out)
        data.write(MAGIC)
        data.writeByte(format)
        data.writeByte(mode)
        data.write(salt)
        data.writeInt(argon2.memoryKib)
        data.writeInt(argon2.iterations)
        data.writeInt(argon2.parallelism)
        data.write(archiveId)
        data.flush()
        return out.toByteArray()
    }

    companion object {
        val MAGIC = "NYXARCH1".toByteArray(Charsets.US_ASCII)
        const val FORMAT = 1
        const val MODE_PASSPHRASE = 1
        const val MODE_SESSION = 2
        const val SALT_BYTES = 16
        const val ID_BYTES = 16
        const val TAG_BYTES = 32
        const val UNSIGNED_SIZE = 8 + 1 + 1 + SALT_BYTES + 12 + ID_BYTES
        const val SIZE = UNSIGNED_SIZE + TAG_BYTES

        /**
         * Floors and caps on what a header may ask a reader to spend, so a hostile file cannot
         * exhaust the phone. The floors are Navia's Argon2 floor (2.0.0): a header below them could
         * not be derived. The memory cap is what a normal device writes (`BackupCrypto.MEMORY_KIB`),
         * and every device reads up to it, a low-RAM one included: it writes less itself but must
         * restore an archive written elsewhere.
         */
        const val MIN_MEMORY_KIB = 64 * 1024
        const val MIN_ITERATIONS = 3
        const val MAX_MEMORY_KIB = 128 * 1024
        const val MAX_ITERATIONS = 10
        const val MAX_PARALLELISM = 4

        /**
         * Reads and checks a header from [input].
         *
         * @throws ArchiveCorruptException on a short read, a wrong magic, an unknown mode or
         *   parameters outside the caps
         * @throws ArchiveTooNewException on a format newer than [FORMAT]
         */
        fun read(input: InputStream): Pair<ArchiveHeader, ByteArray> {
            val raw = ByteArray(SIZE)
            try {
                DataInputStream(input).readFully(raw)
            } catch (e: EOFException) {
                throw ArchiveCorruptException("Header is cut short", e)
            }
            val magic = raw.copyOfRange(0, MAGIC.size)
            if (!magic.contentEquals(MAGIC)) throw ArchiveCorruptException("Not a Nyx archive")
            val data = DataInputStream(java.io.ByteArrayInputStream(raw, MAGIC.size, SIZE - MAGIC.size))
            val format = data.readUnsignedByte()
            if (format > FORMAT) throw ArchiveTooNewException("Archive format $format")
            if (format < 1) throw ArchiveCorruptException("Unknown format")
            val mode = data.readUnsignedByte()
            if (mode != MODE_PASSPHRASE && mode != MODE_SESSION) throw ArchiveCorruptException("Unknown mode")
            val salt = ByteArray(SALT_BYTES).also { data.readFully(it) }
            val m = data.readInt()
            val t = data.readInt()
            val p = data.readInt()
            val id = ByteArray(ID_BYTES).also { data.readFully(it) }
            if (mode == MODE_PASSPHRASE) {
                if (m !in MIN_MEMORY_KIB..MAX_MEMORY_KIB || t !in MIN_ITERATIONS..MAX_ITERATIONS || p !in 1..MAX_PARALLELISM) {
                    throw ArchiveCorruptException("Key cost out of range")
                }
            }
            val tag = ByteArray(TAG_BYTES).also { data.readFully(it) }
            return ArchiveHeader(format, mode, salt, Argon2Params(m, t, p), id, tag) to raw
        }
    }
}

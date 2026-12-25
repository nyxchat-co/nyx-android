package com.nyx.nyxchat.data.crypto

import com.nyx.nyxchat.domain.crypto.Argon2Params
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The vault bytes are not a vault this version can read: wrong length, magic or cost parameters. */
class VaultFormatException(message: String) : Exception(message)

/**
 * The part of the vault that is authenticated by the PIN block: the Argon2id cost and the PIN
 * salt, with the [flags] beside them.
 *
 * [aad] is the PIN block's associated data: [bytes] with the flags byte zeroed. The flags are
 * metadata that change without the PIN (the biometric block is added or removed),
 * so they cannot be bound to a block only the PIN can rewrite; the cost and the salt can, so
 * neither can be swapped for a cheaper one.
 */
class VaultHeader(
    val flags: Int,
    val memoryKib: Int,
    val iterations: Int,
    val parallelism: Int,
    pinSalt: ByteArray,
) {
    val pinSalt: ByteArray = pinSalt.copyOf()

    val hasBiometricBlock: Boolean get() = flags and FLAG_BIO != 0

    /** Onboarding finished on this vault. */
    val committed: Boolean get() = flags and FLAG_COMMITTED != 0

    /** The KEK is bound to the Keystore key made without the unlocked-device binding (`@KekMacUnbound`). */
    val kekUnbound: Boolean get() = flags and FLAG_KEK_UNBOUND != 0

    /** Made where no OS store held a device key: the KEK is derived from the secret alone. */
    val noDeviceKey: Boolean get() = flags and FLAG_NO_DEVICE_KEY != 0

    val argon2: Argon2Params get() = Argon2Params(memoryKib, iterations, parallelism)

    fun withFlags(newFlags: Int): VaultHeader = VaultHeader(newFlags, memoryKib, iterations, parallelism, pinSalt)

    /** The header as stored: magic, flags, cost, salt. */
    fun bytes(): ByteArray = ByteBuffer.allocate(HEADER_BYTES).order(ByteOrder.BIG_ENDIAN)
        .put(KeyVaultFile.MAGIC)
        .put(flags.toByte())
        .putInt(memoryKib)
        .put(iterations.toByte())
        .put(parallelism.toByte())
        .put(pinSalt)
        .array()

    /** The PIN block's associated data: [bytes] with the flags byte zeroed. */
    fun aad(): ByteArray = bytes().also { it[FLAGS_OFFSET] = 0 }

    companion object {
        const val FLAG_BIO = 0x01
        const val FLAG_COMMITTED = 0x04
        const val FLAG_KEK_UNBOUND = 0x08
        const val FLAG_NO_DEVICE_KEY = 0x10
        const val SALT_BYTES = 16
        const val FLAGS_OFFSET = 6
        const val HEADER_BYTES = 6 + 1 + 4 + 1 + 1 + SALT_BYTES
    }
}

/**
 * The key vault's file layout and nothing else, so the JVM tests cover it. Big-endian, fixed:
 *
 * ```
 * magic "NYXKV2"(6) | flags u8 | argon m_kib u32 | argon t u8 | argon p u8 | pinSalt[16]
 * | pinNonce[12]    | pinCt[80]      (64 bytes of keys + the 16-byte GCM tag)
 * | bioIv[12]       | bioCt[80]      (zero-filled when the biometric flag is clear)
 * | duressNonce[12] | duressCt[80]   (random bytes when no duress PIN is set)
 * | duressMark[32]                   (random bytes when no duress PIN is set)
 * ```
 *
 * Three AEAD blocks, and their associated data differs on purpose:
 * - the PIN block's is [VaultHeader.aad], so the cost and the salt are bound to it;
 * - the biometric block's is [bioAad]: the magic and its own IV, and neither the salt nor the
 *   flags. Changing the PIN draws a new salt and re-wraps only the PIN block, and the biometric
 *   block, which only a fingerprint prompt can rewrite, keeps decrypting;
 * - the duress block's is [duressAad]: the PIN block's with a label, so it is bound to the salt
 *   too and a PIN change leaves it unreadable.
 *
 * The PIN and biometric blocks wrap the same 64 key bytes. The duress block wraps 64 random
 * bytes under the duress PIN's own key: opening it is the only thing it is for. It is always
 * present and the same size, and no flag says whether a duress PIN is set: the slot is random
 * bytes until one is, so the file's length and content class never differ. [duressMark] is what
 * tells them apart, and only to whoever holds the data keys ([KeyVault.duressPinSet]). Under the same
 * keys it can also say that the vault's move turned a duress PIN off ([KeyVault.duressPinDropped]).
 */
class VaultFile(
    val header: VaultHeader,
    val pinNonce: ByteArray,
    val pinCt: ByteArray,
    val bioIv: ByteArray,
    val bioCt: ByteArray,
    val duressNonce: ByteArray,
    val duressCt: ByteArray,
    val duressMark: ByteArray,
) {
    /** This file under [header]; every other field as it is, so no rebuild can drop one. */
    fun withHeader(header: VaultHeader): VaultFile = VaultFile(header, pinNonce, pinCt, bioIv, bioCt, duressNonce, duressCt, duressMark)

    /** This file with a new PIN block under [header]; the biometric block and the duress slot as they are. */
    fun withPin(header: VaultHeader, pinNonce: ByteArray, pinCt: ByteArray): VaultFile = VaultFile(header, pinNonce, pinCt, bioIv, bioCt, duressNonce, duressCt, duressMark)

    /** This file with [header] and a new biometric block; the PIN block and the duress slot as they are. */
    fun withBio(header: VaultHeader, bioIv: ByteArray, bioCt: ByteArray): VaultFile = VaultFile(header, pinNonce, pinCt, bioIv, bioCt, duressNonce, duressCt, duressMark)

    /** This file with a new duress slot and mark; the header and the other two blocks as they are. */
    fun withDuress(duressNonce: ByteArray, duressCt: ByteArray, duressMark: ByteArray): VaultFile = VaultFile(header, pinNonce, pinCt, bioIv, bioCt, duressNonce, duressCt, duressMark)
}

object KeyVaultFile {
    val MAGIC: ByteArray = "NYXKV2".toByteArray(Charsets.US_ASCII)
    const val NONCE_BYTES = 12
    const val CT_BYTES = 80
    const val MARK_BYTES = 32
    const val FILE_BYTES = VaultHeader.HEADER_BYTES + 3 * (NONCE_BYTES + CT_BYTES) + MARK_BYTES

    // Navia's Argon2 floor (2.0.0): a vault cheaper than this could not be unlocked
    private const val MIN_MEMORY_KIB = 65536
    private const val MIN_ITERATIONS = 3
    private const val MAX_MEMORY_KIB = 262144
    private const val MAX_ITERATIONS = 10
    private const val MAX_PARALLELISM = 4

    private val DURESS_LABEL = "duress".toByteArray(Charsets.US_ASCII)

    /** The biometric block's associated data: the magic and [bioIv]. */
    fun bioAad(bioIv: ByteArray): ByteArray = MAGIC + bioIv

    /** The duress block's associated data: the PIN block's ([VaultHeader.aad]) and the label "duress". */
    fun duressAad(header: VaultHeader): ByteArray = header.aad() + DURESS_LABEL

    fun encode(file: VaultFile): ByteArray {
        require(file.pinNonce.size == NONCE_BYTES && file.pinCt.size == CT_BYTES) { "PIN block has the wrong size" }
        require(file.bioIv.size == NONCE_BYTES && file.bioCt.size == CT_BYTES) { "Biometric block has the wrong size" }
        require(file.duressNonce.size == NONCE_BYTES && file.duressCt.size == CT_BYTES) { "Duress block has the wrong size" }
        require(file.duressMark.size == MARK_BYTES) { "Duress mark has the wrong size" }
        return file.header.bytes() + file.pinNonce + file.pinCt + file.bioIv + file.bioCt + file.duressNonce + file.duressCt + file.duressMark
    }

    /** @throws VaultFormatException when [bytes] are not a vault this version reads */
    fun decode(bytes: ByteArray): VaultFile {
        if (bytes.size != FILE_BYTES) throw VaultFormatException("Vault has the wrong length")
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        val magic = ByteArray(MAGIC.size).also(buffer::get)
        if (!magic.contentEquals(MAGIC)) throw VaultFormatException("Vault has the wrong magic")
        val flags = buffer.get().toInt() and 0xFF
        val memoryKib = buffer.int
        val iterations = buffer.get().toInt() and 0xFF
        val parallelism = buffer.get().toInt() and 0xFF
        if (memoryKib !in MIN_MEMORY_KIB..MAX_MEMORY_KIB || iterations !in MIN_ITERATIONS..MAX_ITERATIONS || parallelism !in 1..MAX_PARALLELISM) {
            throw VaultFormatException("Vault has unusable cost parameters")
        }
        val salt = ByteArray(VaultHeader.SALT_BYTES).also(buffer::get)
        val pinNonce = ByteArray(NONCE_BYTES).also(buffer::get)
        val pinCt = ByteArray(CT_BYTES).also(buffer::get)
        val bioIv = ByteArray(NONCE_BYTES).also(buffer::get)
        val bioCt = ByteArray(CT_BYTES).also(buffer::get)
        val duressNonce = ByteArray(NONCE_BYTES).also(buffer::get)
        val duressCt = ByteArray(CT_BYTES).also(buffer::get)
        val duressMark = ByteArray(MARK_BYTES).also(buffer::get)
        return VaultFile(VaultHeader(flags, memoryKib, iterations, parallelism, salt), pinNonce, pinCt, bioIv, bioCt, duressNonce, duressCt, duressMark)
    }
}

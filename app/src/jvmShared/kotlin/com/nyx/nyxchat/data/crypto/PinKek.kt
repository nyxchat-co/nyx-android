package com.nyx.nyxchat.data.crypto

import com.google.crypto.tink.subtle.Hkdf
import com.nyx.nyxchat.data.security.KekMac
import com.nyx.nyxchat.data.security.KekMacUnbound
import com.nyx.nyxchat.data.security.PinMacKey
import com.nyx.nyxchat.domain.crypto.Argon2Kdf
import com.nyx.nyxchat.domain.crypto.Argon2Params
import java.nio.CharBuffer
import java.text.Normalizer
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The two key-encryption keys one PIN gives: [pin] opens the vault's PIN block, [duress] its duress
 * block. The caller [zero]es both.
 */
class VaultKeks(
    val pin: ByteArray,
    val duress: ByteArray,
) {
    fun zero() {
        pin.fill(0)
        duress.fill(0)
    }

    override fun toString(): String = "VaultKeks([REDACTED])"
}

/**
 * The key-encryption keys of the vault's PIN block and duress block:
 * `KEK = HKDF-SHA256(ikm = a || h, salt = pinSalt, info = "nyx-kek-v1")` for the PIN block and the
 * same ikm and salt with `info = "nyx-duress-v1"` for the duress block, with
 * `a = Argon2id(PIN, pinSalt, cost from the header)` and `h = HMAC-SHA256(Keystore KEK key, a)`.
 * One Argon2 run and one Keystore MAC give both, so a PIN check costs the same whichever key opens.
 *
 * `h` comes from the `@KekMac` key, or from the `@KekMacUnbound` one when the header says so
 * ([VaultHeader.kekUnbound]): the vault records which key it is bound to. A vault whose header says
 * [VaultHeader.noDeviceKey] was made where no OS store held a key: its ikm is `a` alone.
 *
 * The Argon2 output alone would leave a copied vault open to an offline search of the 10^6 PINs;
 * the Keystore MAC inside the KEK makes a copied vault worthless off this device. The cost is read
 * from the vault's header, so it can change later without a migration.
 *
 * Every array made here, the PIN bytes, `a`, `h` and the input keying material, is zeroed in
 * `finally`; the caller zeroes the returned [VaultKeks]. The PIN reaches this as a [String], which cannot
 * be wiped.
 */
@Singleton
class PinKek
@Inject
constructor(
    private val argon2: Argon2Kdf,
    @KekMac private val macKey: PinMacKey,
    @KekMacUnbound private val unboundMacKey: PinMacKey,
) {
    internal constructor(argon2: Argon2Kdf, macKey: PinMacKey) : this(argon2, macKey, macKey)

    /** False when no OS store holds the device key, so a new vault is written without it ([VaultHeader.noDeviceKey]). */
    val deviceBound: Boolean get() = macKey.deviceBound

    /** True when a vault belongs under the `@KekMacUnbound` key on this device ([PinMacKey.retired]). */
    val boundKeyRetired: Boolean get() = unboundMacKey !== macKey && macKey.retired

    /** The Argon2id cost a new vault is written with. */
    fun defaultParams(): Argon2Params = Argon2Params(
        memoryKib = MEMORY_KIB,
        iterations = ITERATIONS,
        parallelism = PARALLELISM,
    )

    /**
     * The KEKs for [pin] under [header]'s salt and cost, or null when the Keystore holds no KEK MAC
     * key and [createKey] is false: a vault made under a lost key can only fail, whatever key
     * replaces it, so unlock never generates one. With [createKey] the key is generated first.
     *
     * @throws java.security.GeneralSecurityException or [java.security.ProviderException] when the
     *   Keystore fails; the Argon2 failure is propagated as it is
     */
    suspend fun derive(pin: String, header: VaultHeader, createKey: Boolean): VaultKeks? {
        var pinBytes: ByteArray? = null
        var a: ByteArray? = null
        var h: ByteArray? = null
        var ikm: ByteArray? = null
        try {
            pinBytes = Normalizer.normalize(CharBuffer.wrap(pin), Normalizer.Form.NFKC).toByteArray(Charsets.UTF_8)
            a = argon2.derive(pinBytes, header.pinSalt, header.argon2)
            if (header.noDeviceKey) {
                ikm = a.copyOf()
            } else {
                val key = if (header.kekUnbound) unboundMacKey else macKey
                h = (if (createKey) key.macCreatingKey(a) else key.macWithExistingKey(a)) ?: return null
                ikm = a + h
            }
            val pinKey = Hkdf.computeHkdf(HKDF_ALGORITHM, ikm, header.pinSalt, INFO, KEK_BYTES)
            return try {
                VaultKeks(pinKey, Hkdf.computeHkdf(HKDF_ALGORITHM, ikm, header.pinSalt, DURESS_INFO, KEK_BYTES))
            } catch (e: Throwable) {
                pinKey.fill(0)
                throw e
            }
        } finally {
            pinBytes?.fill(0)
            a?.fill(0)
            h?.fill(0)
            ikm?.fill(0)
        }
    }

    /**
     * Deletes both KEK MAC keys from the Keystore, which ends every KEK this device can derive: the
     * crypto-erase of a duress unlock. A vault that moved to the unbound key leaves the bound one
     * behind, so both go whichever the vault was under. Nothing happens when there is none. Both are
     * tried whatever the first does.
     *
     * @throws java.security.GeneralSecurityException when the Keystore fails
     */
    fun destroyKey() {
        try {
            macKey.delete()
        } finally {
            destroyUnboundKey()
        }
    }

    /** True when the `@KekMacUnbound` key exists and the Keystore takes a MAC under it. */
    fun unboundKeyReady(): Boolean = unboundMacKey.macWithExistingKey(ByteArray(KEK_BYTES))?.fill(0) != null

    /** Generates the `@KekMacUnbound` key and takes a MAC under it; a key that cannot MAC is not kept. */
    fun prepareUnboundKey() {
        unboundMacKey.macCreatingKey(ByteArray(KEK_BYTES)).fill(0)
    }

    /** Deletes the `@KekMacUnbound` key alone: only for one that no vault is under. */
    fun destroyUnboundKey() {
        if (unboundMacKey !== macKey) unboundMacKey.delete()
    }

    private companion object {
        const val HKDF_ALGORITHM = "HmacSha256"
        val INFO = "nyx-kek-v1".toByteArray(Charsets.US_ASCII)
        val DURESS_INFO = "nyx-duress-v1".toByteArray(Charsets.US_ASCII)
        const val KEK_BYTES = 32

        // Navia's Argon2 floor (2.0.0): 64 MiB, 3 passes. Below it the derivation is refused, so
        // every device pays the same memory.
        const val MEMORY_KIB = 65536
        const val ITERATIONS = 3
        const val PARALLELISM = 1
    }
}

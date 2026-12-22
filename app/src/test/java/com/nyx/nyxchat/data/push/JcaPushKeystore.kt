package com.nyx.nyxchat.data.push

import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * [PushKeystore] over plain JCA keys held in memory, for the JVM and Robolectric, which have no
 * AndroidKeyStore. It keeps the Keystore's shape: an imported device push key only decrypts, and
 * the state key never leaves this object.
 *
 * [importedKeys] shows what a test imported, by alias; [stateKeyLost] makes the state key
 * unusable, as a Keystore that lost it would.
 */
class JcaPushKeystore : PushKeystore {
    /** The raw bytes of each device push key imported, by alias. */
    val importedKeys = linkedMapOf<String, ByteArray>()

    /** Every alias imported, in order, repeats included. */
    val imports = mutableListOf<String>()

    /** Every alias deleted, in order, repeats included. */
    val deletions = mutableListOf<String>()

    /** When true, the state key opens nothing, as after the Keystore lost it. */
    var stateKeyLost = false

    private val stateKey = ByteArray(32).also(SecureRandom()::nextBytes)

    override fun sealState(plaintext: ByteArray, aad: ByteArray): ByteArray {
        val nonce = ByteArray(NONCE_LENGTH).also(SecureRandom()::nextBytes)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(stateKey, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(aad)
        return nonce + cipher.doFinal(plaintext)
    }

    override fun openState(sealed: ByteArray, aad: ByteArray): ByteArray {
        if (stateKeyLost) throw GeneralSecurityException("state key lost")
        if (sealed.size < NONCE_LENGTH + TAG_BITS / 8) throw AEADBadTagException("too short")
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(stateKey, "AES"), GCMParameterSpec(TAG_BITS, sealed, 0, NONCE_LENGTH))
        cipher.updateAAD(aad)
        return cipher.doFinal(sealed, NONCE_LENGTH, sealed.size - NONCE_LENGTH)
    }

    override fun importDeviceKey(alias: String, key: ByteArray) {
        importedKeys[alias] = key.copyOf()
        imports += alias
    }

    override fun openWithDeviceKey(alias: String, nonce: ByteArray, ciphertext: ByteArray, aad: ByteArray): ByteArray? {
        val key = importedKeys[alias] ?: return null
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
            cipher.updateAAD(aad)
            cipher.doFinal(ciphertext)
        } catch (e: GeneralSecurityException) {
            null
        }
    }

    override fun deleteDeviceKey(alias: String) {
        importedKeys.remove(alias)
        deletions += alias
    }

    /** Seals [plaintext] under the device push key held at [alias] with [nonce], as the mediator seals a wake's `p`. */
    fun sealAsMediator(alias: String, nonce: ByteArray, plaintext: ByteArray): ByteArray = sealWith(importedKeys.getValue(alias), nonce, plaintext)

    companion object {
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val NONCE_LENGTH = 12
        private const val TAG_BITS = 128

        /** `nonce ‖ ciphertext ‖ tag` of [plaintext] under [key], with the wake AAD `nyx-push/1`. */
        fun sealWith(key: ByteArray, nonce: ByteArray, plaintext: ByteArray): ByteArray {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
            cipher.updateAAD("nyx-push/1".toByteArray(Charsets.US_ASCII))
            return nonce + cipher.doFinal(plaintext)
        }
    }
}

package com.nyx.nyxchat.desktop.security

import com.nyx.nyxchat.data.push.PushKeystore
import com.nyx.nyxchat.data.security.PinMacKey
import com.nyx.nyxchat.data.security.KekMac
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The state key is derived from the device-bound key the vault already holds, so a copy of the files
 * without this computer's store opens nothing. No push reaches the desktop, so a device key is only
 * kept for the life of the process.
 */
@Singleton
class DesktopPushKeystore @Inject constructor(@KekMac private val deviceKey: PinMacKey) : PushKeystore {
    private val random = SecureRandom()
    private val deviceKeys = ConcurrentHashMap<String, ByteArray>()

    override fun sealState(plaintext: ByteArray, aad: ByteArray): ByteArray {
        val nonce = ByteArray(NONCE_LENGTH).also(random::nextBytes)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, stateKey(), GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(aad)
        return nonce + cipher.doFinal(plaintext)
    }

    override fun openState(sealed: ByteArray, aad: ByteArray): ByteArray {
        if (sealed.size < NONCE_LENGTH + TAG_BITS / Byte.SIZE_BITS) throw GeneralSecurityException("Sealed state too short")
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, stateKey(), GCMParameterSpec(TAG_BITS, sealed, 0, NONCE_LENGTH))
        cipher.updateAAD(aad)
        return cipher.doFinal(sealed, NONCE_LENGTH, sealed.size - NONCE_LENGTH)
    }

    override fun importDeviceKey(alias: String, key: ByteArray) {
        deviceKeys[alias] = key.copyOf()
    }

    override fun openWithDeviceKey(alias: String, nonce: ByteArray, ciphertext: ByteArray, aad: ByteArray): ByteArray? {
        val key = deviceKeys[alias] ?: return null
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
        deviceKeys.remove(alias)?.fill(0)
    }

    private fun stateKey() = SecretKeySpec(deviceKey.macCreatingKey(STATE_KEY_LABEL), "AES")

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val NONCE_LENGTH = 12
        const val TAG_BITS = 128
        val STATE_KEY_LABEL = "nyx_push_state_key".toByteArray()
    }
}

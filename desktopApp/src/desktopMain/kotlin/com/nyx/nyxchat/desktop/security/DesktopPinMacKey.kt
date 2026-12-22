package com.nyx.nyxchat.desktop.security

import com.nyx.nyxchat.data.security.PinMacKey
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * [PinMacKey] over a random 32-byte key that the OS keeps in [store]. The key leaves the store only
 * for the length of one MAC, and the array that carried it is zeroed after.
 */
class DesktopPinMacKey(private val store: DeviceSecretStore) : PinMacKey {
    override val deviceBound: Boolean by lazy { store.available }

    @Synchronized
    override fun macCreatingKey(data: ByteArray): ByteArray {
        val key = store.read() ?: ByteArray(KEY_BYTES).also { fresh ->
            SecureRandom().nextBytes(fresh)
            try {
                store.write(fresh)
            } catch (e: Exception) {
                fresh.fill(0)
                throw e
            }
        }
        return macAndZero(key, data)
    }

    @Synchronized
    override fun macWithExistingKey(data: ByteArray): ByteArray? = store.read()?.let { key -> macAndZero(key, data) }

    @Synchronized
    override fun delete() = store.delete()

    private fun macAndZero(key: ByteArray, data: ByteArray): ByteArray = try {
        Mac.getInstance(HMAC).run {
            init(SecretKeySpec(key, HMAC))
            doFinal(data)
        }
    } finally {
        key.fill(0)
    }

    private companion object {
        const val KEY_BYTES = 32
        const val HMAC = "HmacSHA256"
    }
}

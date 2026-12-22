package com.nyx.nyxchat.data.push

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.KeyProtection
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [PushKeystore] over the Android Keystore.
 *
 * The push state key is generated in the Keystore and never leaves it. A device push key is
 * imported with `KeyProtection` (API 23+) for decryption only, block mode GCM, no padding and no
 * user authentication, so a background `onMessageReceived` can use it once the device has been
 * unlocked after boot (`docs/protocols/push.md`). Constructing this class touches nothing;
 * the Keystore is loaded on the first call.
 */
@Singleton
class AndroidPushKeystore
@Inject
constructor() : PushKeystore {
    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val STATE_KEY_ALIAS = "nyx_push_state_key"
        const val NONCE_LENGTH = 12
        const val TAG_BITS = 128
        const val KEY_BITS = 256
    }

    private val keyStore: KeyStore by lazy { KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) } }

    override fun sealState(plaintext: ByteArray, aad: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, stateKey())
        cipher.updateAAD(aad)
        val ciphertext = cipher.doFinal(plaintext)
        return cipher.iv + ciphertext
    }

    override fun openState(sealed: ByteArray, aad: ByteArray): ByteArray {
        if (sealed.size < NONCE_LENGTH + TAG_BITS / Byte.SIZE_BITS) throw GeneralSecurityException("Sealed state too short")
        val key = keyStore.getKey(STATE_KEY_ALIAS, null) as? SecretKey ?: throw GeneralSecurityException("No push state key")
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, sealed, 0, NONCE_LENGTH))
        cipher.updateAAD(aad)
        return cipher.doFinal(sealed, NONCE_LENGTH, sealed.size - NONCE_LENGTH)
    }

    override fun importDeviceKey(alias: String, key: ByteArray) {
        val protection = KeyProtection.Builder(KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setUserAuthenticationRequired(false)
            .build()
        keyStore.setEntry(alias, KeyStore.SecretKeyEntry(SecretKeySpec(key, KeyProperties.KEY_ALGORITHM_AES)), protection)
    }

    override fun openWithDeviceKey(alias: String, nonce: ByteArray, ciphertext: ByteArray, aad: ByteArray): ByteArray? = try {
        (keyStore.getKey(alias, null) as? SecretKey)?.let { key ->
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce))
            cipher.updateAAD(aad)
            cipher.doFinal(ciphertext)
        }
    } catch (e: Exception) {
        // A wake sealed under another key fails its tag here. So does a Keystore that cannot be
        // loaded, an entry it cannot read (UnrecoverableKeyException, KeyStoreException) and a
        // failure of the Keystore daemon (ProviderException): each opens nothing, and the caller
        // tries the other slot.
        null
    }

    override fun deleteDeviceKey(alias: String) {
        if (keyStore.containsAlias(alias)) keyStore.deleteEntry(alias)
    }

    /** The push state key, generated the first time it is needed. */
    @Synchronized
    private fun stateKey(): SecretKey = keyStore.getKey(STATE_KEY_ALIAS, null) as? SecretKey ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).run {
        init(
            KeyGenParameterSpec.Builder(STATE_KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(KEY_BITS)
                .setUserAuthenticationRequired(false)
                .build(),
        )
        generateKey()
    }
}

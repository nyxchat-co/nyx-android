package com.nyx.nyxchat.data.security

import android.content.Context
import android.os.Build
import android.security.KeyStoreException
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import androidx.annotation.RequiresApi
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import java.security.UnrecoverableKeyException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [BiometricKeyWrap] over the Android Keystore: AES-256-GCM under `nyx_bio_wrap_key`, per-use
 * `BIOMETRIC_STRONG` (`setUserAuthenticationParameters(0, AUTH_BIOMETRIC_STRONG)` on API 30+,
 * `setUserAuthenticationValidityDurationSeconds(-1)` before), invalidated by a biometric
 * enrolment, and, on API 28+, usable only on an unlocked device. StrongBox is tried first and a
 * [ProviderException] falls back to a key without it, as the PIN MAC key does. Constructing this
 * touches nothing; the Keystore is loaded on the first call.
 *
 * A phone whose Keystore refuses the unlocked-device binding while it is unlocked gets the key
 * without that binding, under [keyAlias] plus `_unbound`: a call on the bound key goes through
 * [withBindingRetry], and its [UnlockedDeviceBindingRefusedException] makes the new key unbound.
 * The biometric binding, its strength and the invalidation by a new enrolment stay. Only one of the
 * two aliases holds a key at a time.
 */
@Singleton
class AndroidBiometricKeyWrap
internal constructor(
    internal val keyAlias: String,
    private val deviceUnlocked: () -> Boolean = { false },
    private val settle: () -> Unit = ::settleForKeystore,
) : BiometricKeyWrap {
    @Inject
    constructor(@ApplicationContext context: Context) : this(KEY_ALIAS, context::deviceUnlocked)

    internal companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "nyx_bio_wrap_key"
        const val KEY_BITS = 256
        const val GCM_TAG_BITS = 128
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val UNBOUND_SUFFIX = "_unbound"

        val logger = Logger.taggedLogger<AndroidBiometricKeyWrap>()
    }

    private val unboundAlias = keyAlias + UNBOUND_SUFFIX

    private val keyStore: KeyStore by lazy { KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) } }

    override fun decryptCipher(iv: ByteArray): BiometricCipher {
        val key = try {
            heldKey()
        } catch (e: UnrecoverableKeyException) {
            // With a cause the Keystore only failed to hand the key over, which can pass; an invalidated key comes with none
            if (e.cause != null) throw e
            null
        } ?: return BiometricCipher.Invalidated
        return try {
            BiometricCipher.Ready(checked(key) { Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.DECRYPT_MODE, key.second, GCMParameterSpec(GCM_TAG_BITS, iv)) } })
        } catch (e: KeyPermanentlyInvalidatedException) {
            logger.security("Biometric wrap key invalidated")
            BiometricCipher.Invalidated
        }
    }

    override fun encryptCipher(preferStrongBox: Boolean): Cipher {
        val key = existingKey() ?: return newKeyEncryptCipher(preferStrongBox)
        return try {
            checked(key) { encryptCipher(key.second) }
        } catch (e: KeyPermanentlyInvalidatedException) {
            // A new enrolment killed the old key: the block it wrapped is unreadable anyway.
            delete()
            newKeyEncryptCipher(preferStrongBox)
        } catch (e: UnlockedDeviceBindingRefusedException) {
            // A bound key the Keystore refuses on an unlocked phone opens nothing either, and this
            // enrolment replaces the block it wrapped
            logger.security("Keystore refuses the biometric wrap key's unlocked-device binding; replacing the key")
            delete()
            newKeyEncryptCipher(preferStrongBox)
        }
    }

    override fun delete() = deleteEach(keyStore, listOf(keyAlias, unboundAlias))

    /** The public codes of KeyStoreException, not KeyMint's: an operation StrongBox pruned while the prompt waited (KeyMint INVALID_OPERATION_HANDLE) comes back as code 15. */
    override fun openFailure(e: GeneralSecurityException): BiometricOpenFailure {
        val code = keystoreErrorCode(e)
        Logger.taggedLogger<AndroidBiometricKeyWrap>().security("Keystore code ${code ?: "unknown"} for the biometric block")
        return when (code) {
            KeyStoreException.ERROR_KEY_OPERATION_EXPIRED -> BiometricOpenFailure.OperationExpired
            KeyStoreException.ERROR_USER_AUTHENTICATION_REQUIRED -> BiometricOpenFailure.NotAuthenticated
            else -> BiometricOpenFailure.Unverifiable
        }
    }

    /** [op] on [key] through [withBindingRetry] when [key] is the bound one. */
    private fun <T> checked(key: Pair<String, SecretKey>, op: () -> T): T = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && key.first == keyAlias) withBindingRetry(deviceUnlocked, settle, op) else op()

    private fun boundKey(): SecretKey? = try {
        keyStore.getKey(keyAlias, null) as? SecretKey
    } catch (e: UnrecoverableKeyException) {
        null
    }

    /** The key with its alias, or null when absent or no longer recoverable. */
    private fun existingKey(): Pair<String, SecretKey>? = try {
        heldKey()
    } catch (e: UnrecoverableKeyException) {
        null
    }

    private fun heldKey(): Pair<String, SecretKey>? = listOf(keyAlias, unboundAlias).firstNotNullOfOrNull { alias -> (keyStore.getKey(alias, null) as? SecretKey)?.let { alias to it } }

    private fun encryptCipher(key: SecretKey): Cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key) }

    /**
     * An encrypt cipher under a new key, or under the one another thread generated first. A bound
     * key the Keystore refuses to make or to use ([UnlockedDeviceBindingRefusedException]) is
     * deleted and replaced by an unbound one; a bound key that fails otherwise is deleted and the
     * failure thrown.
     */
    @Synchronized
    private fun newKeyEncryptCipher(preferStrongBox: Boolean): Cipher {
        existingKey()?.let { key -> return checked(key) { encryptCipher(key.second) } }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return encryptCipher(generate(keyAlias, preferStrongBox, bindToUnlockedDevice = false))
        return try {
            withBindingRetry(deviceUnlocked, settle) { encryptCipher(boundKey() ?: generate(keyAlias, preferStrongBox, bindToUnlockedDevice = true)) }
        } catch (e: Exception) {
            try {
                delete()
            } catch (deleteFailure: Exception) {
                e.addSuppressed(deleteFailure)
            }
            if (e !is UnlockedDeviceBindingRefusedException) throw e
            logger.security("Keystore refuses the biometric wrap key's unlocked-device binding while the device is unlocked; generating it without that binding")
            encryptCipher(generate(unboundAlias, preferStrongBox, bindToUnlockedDevice = false))
        }
    }

    private fun generate(alias: String, preferStrongBox: Boolean, bindToUnlockedDevice: Boolean): SecretKey {
        if (preferStrongBox && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            Api28.generateInStrongBox(::generate, specBuilder(alias, bindToUnlockedDevice))?.let { return it }
        } else {
            logger.d("Generating the biometric wrap key without StrongBox")
        }
        return generate(specBuilder(alias, bindToUnlockedDevice).build())
    }

    private fun specBuilder(alias: String, bindToUnlockedDevice: Boolean): KeyGenParameterSpec.Builder {
        val builder = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(KEY_BITS)
            .setUserAuthenticationRequired(true)
            .setInvalidatedByBiometricEnrollment(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Api30.requireStrongBiometricPerUse(builder)
        } else {
            @Suppress("DEPRECATION")
            builder.setUserAuthenticationValidityDurationSeconds(-1)
        }
        if (bindToUnlockedDevice && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) Api28.requireUnlockedDevice(builder)
        return builder
    }

    private fun generate(spec: KeyGenParameterSpec): SecretKey = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).run {
        init(spec)
        generateKey()
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private object Api30 {
        fun requireStrongBiometricPerUse(builder: KeyGenParameterSpec.Builder) {
            builder.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
        }
    }

    /** StrongBox and unlocked-device calls, in a class of their own so API 26-27 never loads them. */
    @RequiresApi(Build.VERSION_CODES.P)
    private object Api28 {
        fun requireUnlockedDevice(builder: KeyGenParameterSpec.Builder) {
            builder.setUnlockedDeviceRequired(true)
        }

        /**
         * The key generated in StrongBox, or null when StrongBox cannot hold it: the device has none
         * (`StrongBoxUnavailableException`) or its StrongBox fails on an authentication-bound AES key
         * (another [ProviderException]). The caller then generates it without StrongBox.
         */
        fun generateInStrongBox(generate: (KeyGenParameterSpec) -> SecretKey, builder: KeyGenParameterSpec.Builder): SecretKey? = try {
            generate(builder.setIsStrongBoxBacked(true).build()).also { logger.d("Biometric wrap key generated in StrongBox") }
        } catch (e: ProviderException) {
            logger.d("StrongBox cannot hold the biometric wrap key; generating it without StrongBox")
            null
        }
    }
}

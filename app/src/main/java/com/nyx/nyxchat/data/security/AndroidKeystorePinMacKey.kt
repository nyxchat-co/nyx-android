package com.nyx.nyxchat.data.security

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import androidx.annotation.RequiresApi
import com.nyx.nyxchat.utils.logging.Logger
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory

/**
 * [PinMacKey] over the Android Keystore.
 *
 * The PIN key is an HMAC-SHA256 key generated in the Keystore for signing only, so its bytes never
 * reach the app process. It lives in StrongBox when the device has one (API 28+) and in the
 * Keystore's default secure hardware otherwise: a StrongBox that refuses the key is asked once
 * more, then falls back to a key created without it. A key the Keystore reports as software-only
 * is logged as a security event. It needs no user authentication, because the PIN screen is what
 * authenticates the user; the PIN gate stays a policy, as for the other keys (`docs/protocols/calls.md`).
 *
 * `setUserAuthenticationRequired(true)` is left off on purpose, and the Keystore does not throttle
 * the calls of code running as the app, so the guess rate through this key is bounded by the
 * Keystore's speed alone (`SECURITY.md`, "PIN Protection"). Binding the key would need the system
 * credential or a biometric for every unlock: a second prompt in front of the PIN, nothing on a
 * phone with no secure lock screen, and the key lost, and the vault with it, when the user removes
 * or resets the lock screen or enrols a new fingerprint. A window of authentication would not
 * throttle either, since the app's own code could mac as often as it likes inside it. Nothing
 * slows that code down but the hardware, which is what the six-digit PIN rests on (`PinPolicy`).
 * Constructing this class touches nothing; the Keystore is loaded on the first call, and a failed
 * load is tried again on the next one.
 *
 * The vault's KEK key is the instance under `nyx_kek_mac_key` (the `@KekMac` binding in
 * `PinModule`). [keyAlias] is a parameter so the device test (`AndroidKeystorePinMacKeyDeviceTest`)
 * works on a key of its own and never on the app's.
 *
 * A key generated on API 28+ with [bindToUnlockedDevice] also needs an unlocked device
 * ([KeyGenParameterSpec.Builder.setUnlockedDeviceRequired]); a key generated earlier keeps the spec
 * it was made with. Some phones' Keystore does not load the super key that binding encrypts under
 * after a fingerprint unlock, and then refuses the key while the device is unlocked: every call on a
 * bound key goes through [withBindingRetry], which throws [UnlockedDeviceBindingRefusedException]
 * for that case so the vault can choose the instance made without the binding (`PinModule`'s
 * `@KekMacUnbound`, under its own alias). A key this instance generates and cannot then use is
 * deleted before the failure is thrown, so the next call starts from no key.
 *
 * On Android 12 to 14 the bound key is [retired]: a new vault takes the instance without the binding.
 */
class AndroidKeystorePinMacKey
internal constructor(
    internal val keyAlias: String,
    private val bindToUnlockedDevice: Boolean = true,
    private val deviceUnlocked: () -> Boolean = { false },
    private val settle: () -> Unit = ::settleForKeystore,
    private val sdk: Int = Build.VERSION.SDK_INT,
) : PinMacKey {
    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_BITS = 256
        const val STRONGBOX_ATTEMPTS = 2

        val logger = Logger.taggedLogger<AndroidKeystorePinMacKey>()
    }

    private val keyStore: KeyStore by lazy { KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) } }

    override fun macCreatingKey(data: ByteArray): ByteArray = existingKey()?.let { key -> checked { mac(key, data) } } ?: macWithNewKey(data)

    override fun macWithExistingKey(data: ByteArray): ByteArray? = existingKey()?.let { key -> checked { mac(key, data) } }

    override fun delete() = deleteEach(keyStore, listOf(keyAlias))

    private fun existingKey(): SecretKey? = keyStore.getKey(keyAlias, null) as? SecretKey

    private fun <T> checked(op: () -> T): T = if (bound) withBindingRetry(deviceUnlocked, settle, op) else op()

    private val bound: Boolean get() = bindToUnlockedDevice && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P

    override val retired: Boolean get() = bindToUnlockedDevice && sdk in Build.VERSION_CODES.S..Build.VERSION_CODES.UPSIDE_DOWN_CAKE

    /** The MAC under a new PIN key, or under the one another thread generated first. */
    @Synchronized
    private fun macWithNewKey(data: ByteArray): ByteArray {
        existingKey()?.let { key -> return checked { mac(key, data) } }
        return try {
            checked { mac(existingKey() ?: generate(), data) }
        } catch (e: Exception) {
            // A key this call made and cannot use is no key: the next call generates afresh
            try {
                delete()
            } catch (deleteFailure: Exception) {
                e.addSuppressed(deleteFailure)
            }
            if (e is UnlockedDeviceBindingRefusedException) logger.security("Keystore refuses the new PIN key's unlocked-device binding while the device is unlocked")
            throw e
        }
    }

    private fun generate(): SecretKey {
        val key = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) Api28.generateInStrongBox(::generate, specBuilder()) else null)
            ?: generate(specBuilder().build())
        warnIfSoftwareOnly(key)
        return key
    }

    @Suppress("DEPRECATION")
    private fun warnIfSoftwareOnly(key: SecretKey) {
        try {
            val info = SecretKeyFactory.getInstance(key.algorithm, ANDROID_KEYSTORE).getKeySpec(key, KeyInfo::class.java) as KeyInfo
            val inSoftware = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                info.securityLevel == KeyProperties.SECURITY_LEVEL_SOFTWARE
            } else {
                !info.isInsideSecureHardware
            }
            if (inSoftware) logger.security("The PIN key is software-only: the Keystore has no secure hardware for it, so a copied vault is not bound to this phone's hardware")
        } catch (e: GeneralSecurityException) {
            logger.d("Could not read the PIN key's KeyInfo")
        }
    }

    private fun specBuilder(): KeyGenParameterSpec.Builder = KeyGenParameterSpec.Builder(keyAlias, KeyProperties.PURPOSE_SIGN)
        .setKeySize(KEY_BITS)
        .setUserAuthenticationRequired(false)
        .also { if (bound) Api28.requireUnlockedDevice(it) }

    private fun generate(spec: KeyGenParameterSpec): SecretKey = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, ANDROID_KEYSTORE).run {
        init(spec)
        generateKey()
    }

    private fun mac(key: SecretKey, data: ByteArray): ByteArray = Mac.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256).run {
        init(key)
        doFinal(data)
    }

    /** StrongBox calls, in a class of their own so API 26-27 never loads them. */
    @RequiresApi(Build.VERSION_CODES.P)
    internal object Api28 {
        fun requireUnlockedDevice(builder: KeyGenParameterSpec.Builder) {
            builder.setUnlockedDeviceRequired(true)
        }

        /**
         * The PIN key generated in StrongBox, or null when StrongBox cannot hold it: the device has
         * none (`StrongBoxUnavailableException`), or its StrongBox fails on the key (another
         * [ProviderException]) twice running. The caller then generates it without StrongBox.
         */
        fun generateInStrongBox(generate: (KeyGenParameterSpec) -> SecretKey, builder: KeyGenParameterSpec.Builder): SecretKey? {
            val spec = builder.setIsStrongBoxBacked(true).build()
            repeat(STRONGBOX_ATTEMPTS) {
                try {
                    return generate(spec).also { logger.d("PIN key generated in StrongBox") }
                } catch (e: ProviderException) {
                    logger.d("StrongBox cannot hold the PIN key")
                }
            }
            logger.d("Generating the PIN key without StrongBox")
            return null
        }
    }
}

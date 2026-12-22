package com.nyx.nyxchat.data.security

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory

/**
 * [AndroidBiometricKeyWrap] against the device's real AndroidKeyStore, for what the JVM tests
 * cannot see: the flags the vault's biometric block depends on. The key must need user
 * authentication for every use, be invalidated by a new biometric enrolment, and on API 30+ accept
 * only `BIOMETRIC_STRONG`. (The unlocked-device flag is set on API 28+ but `KeyInfo` has no getter
 * for it at any API level, so it cannot be read back.) A cipher it hands out must not
 * work before a prompt has authorised it.
 *
 * Needs no enrolled biometric: generating the key and reading its [KeyInfo] never prompt. Works on
 * a key under [TEST_ALIAS], deleted before and after each test, never on the app's own.
 */
@RunWith(AndroidJUnit4::class)
class BiometricKeyWrapDeviceTest {
    private val keyStore: KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
    private val wrap = AndroidBiometricKeyWrap(TEST_ALIAS)

    @Before
    @After
    fun deleteTestKey() {
        for (alias in listOf(TEST_ALIAS, UNBOUND_TEST_ALIAS)) {
            if (keyStore.containsAlias(alias)) keyStore.deleteEntry(alias)
        }
    }

    @Test
    fun a_key_under_the_unbound_alias_is_used_and_deleted() {
        // Given - the key a phone whose Keystore refuses the unlocked-device binding ends up with
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).run {
            init(
                KeyGenParameterSpec.Builder(UNBOUND_TEST_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            generateKey()
        }

        // When
        wrap.encryptCipher()

        // Then - it is the key in use, and no bound key was made beside it
        assertFalse(keyStore.containsAlias(TEST_ALIAS))
        wrap.delete()
        assertFalse(keyStore.containsAlias(UNBOUND_TEST_ALIAS))
    }

    @Test
    fun the_key_needs_authentication_for_every_use_and_is_invalidated_by_a_new_enrolment() {
        // When
        wrap.encryptCipher()

        // Then
        val info = keyInfo(testKey())
        assertEquals(KeyProperties.KEY_ALGORITHM_AES, testKey().algorithm)
        assertNull("the key's bytes left the Keystore", testKey().encoded)
        assertEquals(256, info.keySize)
        assertTrue(info.isUserAuthenticationRequired)
        assertTrue(info.isInvalidatedByBiometricEnrollment)
        assertEquals(KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT, info.purposes)
        // Per-use authentication: no validity window
        assertTrue("a validity window was set: ${info.userAuthenticationValidityDurationSeconds}", info.userAuthenticationValidityDurationSeconds <= 0)
    }

    @SdkSuppress(minSdkVersion = Build.VERSION_CODES.R)
    @Test
    fun the_key_accepts_only_strong_biometrics() {
        wrap.encryptCipher()

        val info = keyInfo(testKey())
        assertEquals(KeyProperties.AUTH_BIOMETRIC_STRONG, info.userAuthenticationType)
        assertFalse(info.userAuthenticationType and KeyProperties.AUTH_DEVICE_CREDENTIAL != 0)
    }

    @Test
    fun the_key_is_generated_once_and_the_alias_is_deleted_by_delete() {
        // When
        wrap.encryptCipher()
        val first = keyStore.getCertificate(TEST_ALIAS)
        wrap.encryptCipher()

        // Then - the second call did not replace the key
        assertTrue(keyStore.containsAlias(TEST_ALIAS))
        assertEquals(first, keyStore.getCertificate(TEST_ALIAS))

        // When
        wrap.delete()

        // Then
        assertFalse(keyStore.containsAlias(TEST_ALIAS))
        wrap.delete()
    }

    @Test
    fun a_missing_key_has_no_decrypt_cipher() {
        assertEquals(BiometricCipher.Invalidated, wrap.decryptCipher(ByteArray(12)))
        assertFalse(keyStore.containsAlias(TEST_ALIAS))
    }

    @Test
    fun a_cipher_does_nothing_before_a_prompt_has_authorised_it() {
        // Given
        val cipher = wrap.encryptCipher()

        // When / Then - the operation needs a user authentication token, which only the prompt gives
        val failure = runCatching { cipher.doFinal(ByteArray(64)) }.exceptionOrNull()
        assertTrue("an unauthorised cipher encrypted: $failure", failure != null)
    }

    private fun testKey(): SecretKey = keyStore.getKey(TEST_ALIAS, null) as SecretKey

    private fun keyInfo(key: SecretKey): KeyInfo = SecretKeyFactory.getInstance(key.algorithm, ANDROID_KEYSTORE).getKeySpec(key, KeyInfo::class.java) as KeyInfo

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val TEST_ALIAS = "nyx_bio_wrap_key_device_test"
        const val UNBOUND_TEST_ALIAS = TEST_ALIAS + "_unbound"
    }
}

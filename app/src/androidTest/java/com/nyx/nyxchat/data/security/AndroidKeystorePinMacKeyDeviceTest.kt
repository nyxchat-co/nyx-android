package com.nyx.nyxchat.data.security

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import com.nyx.nyxchat.data.security.di.PinModule
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyStore
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory

/**
 * [AndroidKeystorePinMacKey] against the device's real AndroidKeyStore, for what the JVM tests
 * cannot see: they run the KEK over `JcaPinMacKey`, which only mimics the Keystore.
 *
 * Pinned here: the unlock path never generates the key, so a vault made under a lost key stays
 * unopenable; the key is generated once and every instance, as after a restart, macs with it;
 * the key is a non-exportable 256-bit HMAC-SHA256 key for signing only, with no user
 * authentication; and it sits in StrongBox on a device that has one, and in the TEE otherwise,
 * which on a device without StrongBox is the fallback from the StrongBox attempt.
 *
 * Every test works on a key under [TEST_ALIAS], deleted before and after each one, never on the
 * app's own PIN key, so a run on a device that holds a real install leaves its PIN working.
 */
@RunWith(AndroidJUnit4::class)
class AndroidKeystorePinMacKeyDeviceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val keyStore: KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    @Before
    @After
    fun deleteTestKey() {
        listOf(TEST_ALIAS).forEach { if (keyStore.containsAlias(it)) keyStore.deleteEntry(it) }
    }

    @Test
    fun never_generates_the_key_on_the_verify_path() {
        // Given - no key
        val pinKey = AndroidKeystorePinMacKey(TEST_ALIAS)

        // When / Then - no mac, and still no key
        assertNull(pinKey.macWithExistingKey(INPUT))
        assertFalse(keyStore.containsAlias(TEST_ALIAS))

        // Given - a key made, then lost
        pinKey.macCreatingKey(INPUT)
        keyStore.deleteEntry(TEST_ALIAS)

        // When / Then - nothing can be checked, and checking leaves no fresh key behind
        assertNull(pinKey.macWithExistingKey(INPUT))
        assertFalse(keyStore.containsAlias(TEST_ALIAS))
    }

    @Test
    fun delete_removes_the_key_for_good_and_a_missing_key_is_no_error() {
        // Given - a key, and a vault MAC taken with it
        val pinKey = AndroidKeystorePinMacKey(TEST_ALIAS)
        pinKey.macCreatingKey(INPUT)
        assertTrue(keyStore.containsAlias(TEST_ALIAS))

        // When - the duress erase deletes it, and deletes again
        pinKey.delete()
        pinKey.delete()

        // Then - gone from the Keystore, and no mac can be taken, from this instance or another
        assertFalse(keyStore.containsAlias(TEST_ALIAS))
        assertNull(pinKey.macWithExistingKey(INPUT))
        assertNull(AndroidKeystorePinMacKey(TEST_ALIAS).macWithExistingKey(INPUT))
    }

    @Test
    fun generates_the_key_once_and_every_instance_macs_with_it() {
        // When
        val pinKey = AndroidKeystorePinMacKey(TEST_ALIAS)
        val first = pinKey.macCreatingKey(INPUT)

        // Then - one key: a second key would give another mac for the same input
        assertTrue(keyStore.containsAlias(TEST_ALIAS))
        assertEquals(32, first.size)
        assertArrayEquals(first, pinKey.macCreatingKey(INPUT))
        assertArrayEquals(first, AndroidKeystorePinMacKey(TEST_ALIAS).macWithExistingKey(INPUT))
        assertFalse(first.contentEquals(pinKey.macCreatingKey(OTHER_INPUT)))
    }

    @Test
    fun the_key_is_a_non_exportable_256_bit_hmac_sha256_signing_key_without_user_authentication() {
        // When
        AndroidKeystorePinMacKey(TEST_ALIAS).macCreatingKey(INPUT)

        // Then
        val key = testKey()
        assertEquals(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, key.algorithm)
        assertNull("the key's bytes left the Keystore", key.encoded)
        val info = keyInfo(key)
        assertEquals(KeyProperties.PURPOSE_SIGN, info.purposes)
        assertEquals(256, info.keySize)
        assertFalse(info.isUserAuthenticationRequired)
    }

    @SdkSuppress(minSdkVersion = Build.VERSION_CODES.S)
    @Test
    fun the_key_is_in_strongbox_when_the_device_has_one_and_in_the_tee_otherwise() {
        // Given - a device with secure hardware to hold it
        val packageManager = context.packageManager
        val hasStrongBox = packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)
        assumeTrue(
            "the device has no secure Keystore hardware",
            hasStrongBox || packageManager.hasSystemFeature(PackageManager.FEATURE_HARDWARE_KEYSTORE),
        )

        // When - on a device without StrongBox the StrongBox attempt fails and the fallback runs
        AndroidKeystorePinMacKey(TEST_ALIAS).macCreatingKey(INPUT)

        // Then
        val expected = if (hasStrongBox) KeyProperties.SECURITY_LEVEL_STRONGBOX else KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT
        assertEquals(expected, keyInfo(testKey()).securityLevel)
    }

    @SdkSuppress(minSdkVersion = Build.VERSION_CODES.P)
    @Test
    fun a_new_key_that_needs_an_unlocked_device_works_while_the_device_is_unlocked() {
        // `KeyInfo` has no getter for the unlocked-device flag at any API level, so the flag cannot
        // be read back; what this pins is that a key created with it on API 28+ (the spec sets it)
        // generates and macs on an unlocked device, and keeps macing as after a restart.
        val first = AndroidKeystorePinMacKey(TEST_ALIAS).macCreatingKey(INPUT)

        assertArrayEquals(first, AndroidKeystorePinMacKey(TEST_ALIAS).macWithExistingKey(INPUT))
    }

    @Test
    fun the_binding_the_vault_gets_is_the_KEK_key_under_its_own_alias() {
        // The real binding of PinModule, which the tests above only imitate with a test alias. No
        // key is made: only the alias it would use is read.
        val binding = PinModule.provideKekMacKey(ApplicationProvider.getApplicationContext<Context>()) as AndroidKeystorePinMacKey
        val unbound = PinModule.provideUnboundKekMacKey() as AndroidKeystorePinMacKey

        assertEquals("nyx_kek_mac_key", binding.keyAlias)
        assertEquals("nyx_kek_mac_key_unbound", unbound.keyAlias)
        val provider = PinModule.Companion::class.java.getMethod("provideKekMacKey", Context::class.java)
        assertTrue("the binding carries @KekMac", provider.isAnnotationPresent(KekMac::class.java))
        val unboundProvider = PinModule.Companion::class.java.getMethod("provideUnboundKekMacKey")
        assertTrue("the unbound binding carries @KekMacUnbound", unboundProvider.isAnnotationPresent(KekMacUnbound::class.java))
    }

    @Test
    fun a_key_made_without_the_unlocked_device_binding_is_read_back_and_deleted() {
        val unbound = AndroidKeystorePinMacKey(UNBOUND_TEST_ALIAS, bindToUnlockedDevice = false)
        try {
            val first = unbound.macCreatingKey(INPUT)

            assertArrayEquals(first, AndroidKeystorePinMacKey(UNBOUND_TEST_ALIAS, bindToUnlockedDevice = false).macWithExistingKey(INPUT))
            assertFalse("the bound alias was touched", keyStore.containsAlias(TEST_ALIAS))
        } finally {
            unbound.delete()
        }
        assertFalse(keyStore.containsAlias(UNBOUND_TEST_ALIAS))
    }

    private fun testKey(): SecretKey = keyStore.getKey(TEST_ALIAS, null) as SecretKey

    private fun keyInfo(key: SecretKey): KeyInfo = SecretKeyFactory.getInstance(key.algorithm, ANDROID_KEYSTORE).getKeySpec(key, KeyInfo::class.java) as KeyInfo

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val UNBOUND_TEST_ALIAS = "nyx_pin_mac_key_device_test_unbound"
        const val TEST_ALIAS = "nyx_pin_mac_key_device_test"

        /** A mac input of the size the PIN record uses: a 16-byte salt and a 6-digit PIN. */
        val INPUT = ByteArray(22) { it.toByte() }
        val OTHER_INPUT = ByteArray(22) { (it + 1).toByte() }
    }
}

package com.nyx.nyxchat.data.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.nyx.nyxchat.TestNyxChatApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.security.KeyStore
import java.security.KeyStoreException
import java.security.ProviderException
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

/**
 * Pins that a Keystore which fails never turns into a MAC through the real
 * [AndroidKeystorePinMacKey]: both calls throw, so the vault's unlock is unverifiable, denied and
 * not counted, and a new vault cannot be written. Robolectric has no AndroidKeyStore provider, so
 * loading the Keystore throws here, as a Keystore daemon that fails does on a device. The key
 * itself, against a real Keystore, is `AndroidKeystorePinMacKeyDeviceTest`'s.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class, sdk = [30])
class AndroidKeystorePinMacKeyTest {

    @Test
    fun `should throw rather than answer when the Keystore cannot be loaded`() {
        // Given - the precondition: without it this test proves nothing
        assertThrows(KeyStoreException::class.java) { KeyStore.getInstance("AndroidKeyStore") }
        val key = AndroidKeystorePinMacKey("nyx_test_alias")

        // When / Then - twice, since a failed load is tried again on the next call
        repeat(2) {
            assertThrows(KeyStoreException::class.java) { key.macWithExistingKey(INPUT) }
            assertThrows(KeyStoreException::class.java) { key.macCreatingKey(INPUT) }
        }
    }

    @Test
    fun `should ask StrongBox once more when it fails, and keep the second key`() {
        // Given - a StrongBox that fails on the first call only
        var calls = 0
        val generate = { _: KeyGenParameterSpec ->
            if (++calls == 1) throw ProviderException("StrongBox busy")
            KEY
        }

        // When
        val key = AndroidKeystorePinMacKey.Api28.generateInStrongBox(generate, builder())

        // Then
        assertSame(KEY, key)
        assertEquals(2, calls)
    }

    @Test
    fun `should give up on StrongBox after the second failure so the caller falls back`() {
        // Given - a StrongBox that always fails
        var calls = 0
        val generate = { _: KeyGenParameterSpec ->
            calls++
            throw ProviderException("no StrongBox")
        }

        // When / Then
        assertNull(AndroidKeystorePinMacKey.Api28.generateInStrongBox(generate, builder()))
        assertEquals(2, calls)
    }

    @Test
    fun `the bound key is retired on API 31 to 34 only, and the unbound one never`() {
        val retired = (26..37).filter { sdk -> AndroidKeystorePinMacKey("nyx_test_alias", sdk = sdk).retired }

        assertEquals((31..34).toList(), retired)
        assertFalse(AndroidKeystorePinMacKey("nyx_test_alias", bindToUnlockedDevice = false, sdk = 34).retired)
    }

    private fun builder() = KeyGenParameterSpec.Builder("nyx_test_alias", KeyProperties.PURPOSE_SIGN)

    private companion object {
        val INPUT = ByteArray(22) { it.toByte() }
        val KEY: SecretKey = SecretKeySpec(ByteArray(32), "HmacSHA256")
    }
}

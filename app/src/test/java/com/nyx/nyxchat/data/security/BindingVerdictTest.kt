package com.nyx.nyxchat.data.security

import android.security.KeyStoreException
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.StrongBoxUnavailableException
import android.security.keystore.UserNotAuthenticatedException
import com.nyx.nyxchat.TestNyxChatApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.security.InvalidKeyException
import java.security.ProviderException

/**
 * Which failures of a key bound to an unlocked device count as the Keystore refusing the binding:
 * only its `LOCKED` on an unlocked device, retried once, and refused only the second time in a row.
 * Robolectric, for the real Keystore exception classes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class, sdk = [34])
class BindingVerdictTest {

    private data class Case(val name: String, val error: Exception, val code: Int?, val deviceUnlocked: Boolean, val strike: Int, val verdict: BindingVerdict)

    @Test
    fun `should refuse the binding only on the second LOCKED in a row on an unlocked device`() {
        val locked = KeyStoreException.ERROR_USER_AUTHENTICATION_REQUIRED
        val generation = ProviderException("Keystore key generation failed")
        val cases = listOf(
            Case("generation refused, first", generation, locked, deviceUnlocked = true, strike = 1, verdict = BindingVerdict.RETRY),
            Case("generation refused, second", generation, locked, deviceUnlocked = true, strike = 2, verdict = BindingVerdict.REFUSED),
            Case("use refused, first", UserNotAuthenticatedException(), null, deviceUnlocked = true, strike = 1, verdict = BindingVerdict.RETRY),
            Case("use refused, second", UserNotAuthenticatedException(), null, deviceUnlocked = true, strike = 2, verdict = BindingVerdict.REFUSED),
            Case("use refused, wrapped", InvalidKeyException("init failed", UserNotAuthenticatedException()), null, deviceUnlocked = true, strike = 2, verdict = BindingVerdict.REFUSED),
            Case("use refused by Android 15 and later, first", InvalidKeyException("Keystore operation failed"), locked, deviceUnlocked = true, strike = 1, verdict = BindingVerdict.RETRY),
            Case("use refused by Android 15 and later, second", InvalidKeyException("Keystore operation failed"), locked, deviceUnlocked = true, strike = 2, verdict = BindingVerdict.REFUSED),
            Case("use refused by Android 15 and later, device locked", InvalidKeyException("Keystore operation failed"), locked, deviceUnlocked = false, strike = 1, verdict = BindingVerdict.RETHROW),
            Case("use failed otherwise", InvalidKeyException("Keystore operation failed"), KeyStoreException.ERROR_KEY_CORRUPTED, deviceUnlocked = true, strike = 1, verdict = BindingVerdict.RETHROW),
            Case("generation refused, device locked", generation, locked, deviceUnlocked = false, strike = 1, verdict = BindingVerdict.RETHROW),
            Case("use refused, device locked by the retry", UserNotAuthenticatedException(), null, deviceUnlocked = false, strike = 2, verdict = BindingVerdict.RETHROW),
            Case("generation failed in the Keystore", generation, KeyStoreException.ERROR_INTERNAL_SYSTEM_ERROR, deviceUnlocked = true, strike = 1, verdict = BindingVerdict.RETHROW),
            Case("Keystore not initialised", generation, KeyStoreException.ERROR_KEYSTORE_UNINITIALIZED, deviceUnlocked = true, strike = 2, verdict = BindingVerdict.RETHROW),
            Case("generation failed with no Keystore code", generation, null, deviceUnlocked = true, strike = 2, verdict = BindingVerdict.RETHROW),
            Case("no StrongBox", StrongBoxUnavailableException("no StrongBox"), null, deviceUnlocked = true, strike = 1, verdict = BindingVerdict.RETHROW),
            Case("key invalidated", KeyPermanentlyInvalidatedException(), null, deviceUnlocked = true, strike = 1, verdict = BindingVerdict.RETHROW),
            Case("Keystore unreadable", java.security.KeyStoreException("keystore down"), null, deviceUnlocked = true, strike = 1, verdict = BindingVerdict.RETHROW),
        )

        for (case in cases) {
            assertEquals(case.name, case.verdict, bindingVerdict(case.error, case.code, case.deviceUnlocked, case.strike))
        }
    }

    @Test
    fun `should pass a refusal the retry clears and refuse one it does not`() {
        var calls = 0
        var settled = 0
        val clearsOnRetry = withBindingRetry(deviceUnlocked = { true }, settle = { settled++ }) {
            if (++calls == 1) throw UserNotAuthenticatedException()
            "mac"
        }
        assertEquals("mac", clearsOnRetry)
        assertEquals(1, settled)

        assertThrows(UnlockedDeviceBindingRefusedException::class.java) {
            withBindingRetry(deviceUnlocked = { true }, settle = {}) { throw UserNotAuthenticatedException() }
        }
        assertThrows(UserNotAuthenticatedException::class.java) {
            withBindingRetry(deviceUnlocked = { false }, settle = {}) { throw UserNotAuthenticatedException() }
        }
    }

    @Test
    fun `DEVICE_LOCKED on an unlocked phone is a stale lock state, not a key that cannot be used`() {
        val deviceLocked = KeyStoreException::class.java.getConstructor(Int::class.java, String::class.java).newInstance(KM_ERROR_DEVICE_LOCKED, "device is locked")
        val stale = mapOf(
            InvalidKeyException("Keystore operation failed", deviceLocked) to true,
            UserNotAuthenticatedException() to false,
        )
        for ((error, expected) in stale) {
            val refusal = assertThrows(UnlockedDeviceBindingRefusedException::class.java) {
                withBindingRetry(deviceUnlocked = { true }, settle = {}) { throw error }
            }
            assertEquals(error.toString(), expected, refusal.lockStateStale)
        }
    }

    private companion object {
        const val KM_ERROR_DEVICE_LOCKED = -72
    }
}

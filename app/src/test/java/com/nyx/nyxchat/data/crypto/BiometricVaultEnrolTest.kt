package com.nyx.nyxchat.data.crypto

import android.os.Build
import android.security.KeyStoreException
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.data.security.BiometricKeyWrap
import com.nyx.nyxchat.domain.auth.BiometricUnsupportedException
import com.nyx.nyxchat.domain.security.PresenceCheck
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.crypto.Cipher
import javax.crypto.IllegalBlockSizeException

/**
 * [BiometricVaultImpl.enrol] when the Keystore refuses a cipher the prompt authorised: the first
 * refusal asks for a key without StrongBox, the second in a row turns enrolment off for this system
 * build, and nothing else counts. Robolectric API 34, for the Keystore's public error codes; the
 * vault and the preferences are stand-ins, the preferences backed by a map.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class, sdk = [34])
class BiometricVaultEnrolTest {
    private val stored = mutableMapOf<String, Any?>()
    private val preferences: UserPreferences = mock {
        on { biometricEnrolRefusals() } doAnswer { stored["refusals"] as Int? ?: 0 }
        on { setBiometricEnrolRefusals(any()) } doAnswer { invocation ->
            stored["refusals"] = invocation.arguments[0]
            Unit
        }
        on { isBiometricRekeyPending() } doAnswer { stored["rekey"] as Boolean? ?: false }
        on { setBiometricRekeyPending(any()) } doAnswer { invocation ->
            stored["rekey"] = invocation.arguments[0]
            Unit
        }
        on { biometricUnsupportedBuild() } doAnswer { stored["build"] as String? }
        on { setBiometricUnsupportedBuild(any()) } doAnswer { invocation ->
            stored["build"] = invocation.arguments[0]
            Unit
        }
    }
    private val cipher: Cipher = Cipher.getInstance("AES/GCM/NoPadding")

    private fun vaultFailingWith(failure: Exception): BiometricVaultImpl {
        val keyVault: KeyVault = mock { onBlocking { addBiometricBlock(any()) } doAnswer { throw failure } }
        return BiometricVaultImpl(
            keyVault,
            mock<BiometricKeyWrap>(),
            preferences,
            Dispatchers.Unconfined,
            { mock<PresenceCheck>() },
            mock(),
        )
    }

    @Test
    fun `should ask for a key without StrongBox, then turn enrolment off for this build`() = runBlocking {
        val refused = keystoreFailure(LOCKED)
        val vault = vaultFailingWith(refused)

        // First refusal: the failure as it is, and the next key without StrongBox
        assertSame(refused, runCatching { vault.enrol(cipher) }.exceptionOrNull())
        assertEquals(true, stored["rekey"])
        assertNull(stored["build"])

        // Second refusal in a row: unsupported on this build, and no enrolment is prepared again
        assertTrue(runCatching { vault.enrol(cipher) }.exceptionOrNull() is BiometricUnsupportedException)
        assertEquals(Build.FINGERPRINT, stored["build"])
        assertTrue(vault.unsupportedOnThisBuild())
        assertTrue(runCatching { vault.prepareEnrol() }.exceptionOrNull() is BiometricUnsupportedException)
    }

    @Test
    fun `should count no other failure and keep enrolment for a new build`() = runBlocking {
        val other = keystoreFailure(SYSTEM_ERROR)
        val vault = vaultFailingWith(other)

        repeat(2) { assertSame(other, runCatching { vault.enrol(cipher) }.exceptionOrNull()) }
        assertNull(stored["refusals"])
        assertNull(stored["build"])

        stored["build"] = "another/build"
        assertEquals(false, vault.unsupportedOnThisBuild())
    }

    /** A cipher failure carrying the Keystore error [responseCode], as `doFinal` throws it. */
    private fun keystoreFailure(responseCode: Int): Exception {
        val cause = KeyStoreException::class.java.getDeclaredConstructor(Int::class.javaPrimitiveType, String::class.java)
            .apply { isAccessible = true }
            .newInstance(responseCode, "keystore")
        return IllegalBlockSizeException().apply { initCause(cause) }
    }

    private companion object {
        // keystore2's ResponseCode values: LOCKED maps to ERROR_USER_AUTHENTICATION_REQUIRED
        const val LOCKED = 2
        const val SYSTEM_ERROR = 4
    }
}

package com.nyx.nyxchat.data.crypto

import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.data.security.BiometricKeyWrap
import com.nyx.nyxchat.data.security.KeystoreLockStateStaleException
import com.nyx.nyxchat.data.security.PinAttemptManager
import com.nyx.nyxchat.domain.auth.BiometricVault
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.security.InvalidKeyException
import java.security.ProviderException

/** A Keystore refusal is logged with its type and the types under it, so that one case can be told from another. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class BiometricVaultRefusalLogTest {
    private val keyVault: KeyVault = mock { onBlocking { biometricIv() } doReturn ByteArray(12) }
    private val wrap: BiometricKeyWrap = mock()
    private val pinAttempts: PinAttemptManager = mock { onBlocking { isLockedOut() } doReturn false }
    private val vault = BiometricVaultImpl(keyVault, wrap, mock(), Dispatchers.Unconfined, dagger.Lazy { mock() }, pinAttempts)

    @Test
    fun `a refused cipher is logged with the refusal's type and its cause's`() = runTest {
        whenever(wrap.decryptCipher(any())).thenAnswer { throw InvalidKeyException("refused", ProviderException()) }

        assertEquals(BiometricVault.UnlockCipher.Unavailable, vault.prepareUnlock())

        val line = ShadowLog.getLogs().single { "InvalidKeyException < ProviderException, Keystore code none" in it.msg }
        assertNull(line.throwable)
    }

    @Test
    fun `a release build's line names the first platform type under one of our own`() {
        val refusal = KeystoreLockStateStaleException(InvalidKeyException("refused"))

        assertEquals("InvalidKeyException", Logger.neutralText(platformCause(refusal)))
    }
}

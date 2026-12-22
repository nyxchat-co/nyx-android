package com.nyx.nyxchat.data.crypto

import com.nyx.nyxchat.data.security.PinAttemptManager
import com.nyx.nyxchat.domain.auth.BiometricVault
import com.nyx.nyxchat.domain.security.PresenceCheck
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import javax.crypto.Cipher

/** A biometric unlock confirms the presence check once when the vault opens, and not otherwise. */
class BiometricVaultImplTest {
    private val keyVault: KeyVault = mock()
    private val presenceCheck: PresenceCheck = mock { onBlocking { confirm() } doReturn false }
    private val pinAttempts: PinAttemptManager = mock { onBlocking { isLockedOut() } doReturn false }
    private val vault = BiometricVaultImpl(keyVault, mock(), mock(), Dispatchers.Unconfined, dagger.Lazy { presenceCheck }, pinAttempts)
    private val cipher: Cipher = mock()

    @Test
    fun `an opened vault confirms once and succeeds`() = runTest {
        org.mockito.kotlin.whenever(keyVault.unlockWithBiometric(any())).thenReturn(KeyVault.Unlock.Opened)

        assertEquals(BiometricVault.UnlockResult.SUCCESS, vault.unlock(cipher))

        verify(presenceCheck, times(1)).confirm()
    }

    @Test
    fun `a mismatch and an unverifiable vault do not confirm`() = runTest {
        org.mockito.kotlin.whenever(keyVault.unlockWithBiometric(any())).thenReturn(KeyVault.Unlock.Mismatch, KeyVault.Unlock.Unverifiable)

        vault.unlock(cipher)
        vault.unlock(cipher)

        verify(presenceCheck, never()).confirm()
    }

    @Test
    fun `an unlock that the presence check erased fails`() = runTest {
        org.mockito.kotlin.whenever(keyVault.unlockWithBiometric(any())).thenReturn(KeyVault.Unlock.Opened)
        org.mockito.kotlin.whenever(presenceCheck.confirm()).thenReturn(true)

        assertEquals(BiometricVault.UnlockResult.ERROR, vault.unlock(cipher))
    }

    @Test
    fun `a PIN lockout makes the fingerprint unavailable and never asks the vault`() = runTest {
        org.mockito.kotlin.whenever(pinAttempts.isLockedOut()).thenReturn(true)

        assertEquals(BiometricVault.UnlockCipher.Unavailable, vault.prepareUnlock())
        assertEquals(BiometricVault.UnlockResult.ERROR, vault.unlock(cipher))

        verify(keyVault, never()).biometricIv()
        verify(keyVault, never()).unlockWithBiometric(any())
        verify(presenceCheck, never()).confirm()
    }
}

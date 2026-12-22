package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.local.database.dao.AccountDao
import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.domain.auth.PinProtector
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoMoreInteractions
import org.mockito.kotlin.whenever

/**
 * Unit tests for the onboarding write path and setup check in [UserRepositoryImpl].
 *
 * These pin the per-preference guarantees of the onboarding write:
 * 1. The name and avatar go to the account row, then the preferences, with the setup-complete flag last
 * 2. The avatar write is skipped when there is no avatar
 * 3. A failed write leaves setup incomplete (fail-secure)
 * 4. isSetupComplete delegates to the stored flag
 */
class UserRepositoryImplTest {
    private val userPreferences: UserPreferences = mock()
    private val accountDao: AccountDao = mock()
    private val pinProtector: PinProtector = mock()

    private lateinit var repository: UserRepositoryImpl

    @Before
    fun setup() {
        repository = UserRepositoryImpl(userPreferences, { accountDao }, pinProtector)
    }

    @Test
    fun `saveOnboardingProfile writes the preferences in order with the setup flag last`() = runTest {
        repository.saveOnboardingProfile(
            displayName = "John Doe",
            avatar = "avatar_url_123",
            biometricsEnabled = true,
        )

        val order = inOrder(accountDao, userPreferences)
        order.verify(accountDao).setDisplayName("John Doe")
        order.verify(accountDao).setAvatar("avatar_url_123")
        order.verify(userPreferences).saveBiometricsEnabled(true)
        order.verify(userPreferences).markSetupComplete()
        verifyNoMoreInteractions(accountDao, userPreferences)
    }

    @Test
    fun `saveOnboardingProfile commits the key vault only after the setup flag is written`() = runTest {
        repository.saveOnboardingProfile("John Doe", null, false)

        val order = inOrder(userPreferences, pinProtector)
        order.verify(userPreferences).markSetupComplete()
        order.verify(pinProtector).commit()
    }

    @Test
    fun `saveOnboardingProfile succeeds when the vault cannot be committed, to be committed at the next launch`() = runTest {
        whenever(pinProtector.commit()).thenThrow(IllegalStateException("disk"))

        repository.saveOnboardingProfile("John Doe", null, false)

        verify(userPreferences).markSetupComplete()
    }

    @Test
    fun `a failed preference write commits no vault`() = runTest {
        whenever(userPreferences.saveBiometricsEnabled(any())).thenThrow(IllegalStateException("disk"))

        runCatching { repository.saveOnboardingProfile("John Doe", null, false) }

        verify(pinProtector, never()).commit()
    }

    @Test
    fun `saveOnboardingProfile skips the avatar write when avatar is null`() = runTest {
        repository.saveOnboardingProfile(
            displayName = "Jane Smith",
            avatar = null,
            biometricsEnabled = false,
        )

        verify(accountDao, never()).setAvatar(any())
        val order = inOrder(accountDao, userPreferences)
        order.verify(accountDao).setDisplayName("Jane Smith")
        order.verify(userPreferences).saveBiometricsEnabled(false)
        order.verify(userPreferences).markSetupComplete()
        verifyNoMoreInteractions(accountDao, userPreferences)
    }

    @Test
    fun `a failed write leaves setup incomplete and propagates the error`() = runTest {
        doThrow(RuntimeException("Storage system unavailable"))
            .whenever(userPreferences)
            .saveBiometricsEnabled(any())

        val error = runCatching {
            repository.saveOnboardingProfile(displayName = "John Doe", avatar = null, biometricsEnabled = true)
        }.exceptionOrNull()

        assertEquals("Storage system unavailable", error?.message)
        verify(userPreferences, never()).markSetupComplete()
    }

    @Test
    fun `isSetupComplete returns true when the stored flag is set`() = runTest {
        whenever(userPreferences.isSetupComplete()).thenReturn(true)

        assertTrue(repository.isSetupComplete())
        verify(userPreferences).isSetupComplete()
    }

    @Test
    fun `isSetupComplete returns false when the stored flag is clear`() = runTest {
        whenever(userPreferences.isSetupComplete()).thenReturn(false)

        assertFalse(repository.isSetupComplete())
        verify(userPreferences).isSetupComplete()
    }

    @Test
    fun `isSetupComplete performs no writes`() = runTest {
        whenever(userPreferences.isSetupComplete()).thenReturn(true)

        repository.isSetupComplete()

        verify(userPreferences).isSetupComplete()
        verifyNoMoreInteractions(userPreferences)
    }
}

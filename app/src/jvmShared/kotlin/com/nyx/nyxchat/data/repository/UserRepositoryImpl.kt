package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.local.database.dao.AccountDao
import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.domain.auth.PinProtector
import com.nyx.nyxchat.domain.model.LockScreenProfile
import com.nyx.nyxchat.domain.model.User
import com.nyx.nyxchat.domain.repository.UserRepository
import com.nyx.nyxchat.utils.logging.Logger
import dagger.Lazy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Implementation of UserRepository that manages user data.
 *
 * This repository handles user profile operations including:
 * - Retrieving current user information
 * - Updating the avatar
 * - Managing onboarding status
 * - Clearing user data for logout
 *
 * The display name and avatar are in the encrypted database, so they are read and written only
 * while the data keys are open. The setup flag and the biometrics choice stay in the encrypted
 * preferences, which the login screen reads before the PIN.
 *
 * @property userPreferences Storage for the setup flag and the biometrics choice
 * @property accountDao The display name and avatar; a [Lazy], so building this repository before
 *   the PIN does not build the database
 */
@Singleton
class UserRepositoryImpl
@Inject
constructor(
    private val userPreferences: UserPreferences,
    private val accountDao: Lazy<AccountDao>,
    private val pinProtector: PinProtector,
) : UserRepository {
    /**
     * Retrieves the current user if setup is complete.
     *
     * @return [User] if onboarding is complete, null otherwise
     */
    override suspend fun getCurrentUser(): User? = withContext(Dispatchers.IO) {
        if (!userPreferences.isSetupComplete()) return@withContext null
        val account = accountDao.get().get()
        User(
            displayName = account?.displayName ?: "User",
            avatar = account?.avatar,
            biometricsEnabled = userPreferences.isBiometricsEnabled(),
        )
    }

    override suspend fun getLockScreenProfile(): LockScreenProfile? = withContext(Dispatchers.IO) {
        if (userPreferences.isSetupComplete()) LockScreenProfile(userPreferences.isBiometricsEnabled()) else null
    }

    /**
     * Updates only the user's avatar URL.
     *
     * @param avatarUrl New avatar URL to set
     */
    override suspend fun updateAvatar(avatarUrl: String) {
        withContext(Dispatchers.IO) {
            accountDao.get().setAvatar(avatarUrl)
        }
    }

    /**
     * Persists the onboarding profile. The setup-complete flag gates the unlock screen and is
     * written last, so a process death part-way through leaves setup incomplete and the next launch
     * routes back to onboarding instead of to a login screen with no PIN.
     * No user ID or account timestamp is written: the app identifies itself per conversation, by DID.
     */
    override suspend fun saveOnboardingProfile(
        displayName: String,
        avatar: String?,
        biometricsEnabled: Boolean,
    ) {
        withContext(Dispatchers.IO) {
            val account = accountDao.get()
            account.setDisplayName(displayName)
            avatar?.let { account.setAvatar(it) }
            userPreferences.saveBiometricsEnabled(biometricsEnabled)
            userPreferences.markSetupComplete()
            commitVault()
        }
    }

    /**
     * Marks the key vault as belonging to a finished setup, after the flag: a cut-off between the
     * two leaves a finished setup with an uncommitted vault, which the next launch commits, and
     * never a committed vault with an unfinished setup, which would lock onboarding out of PIN
     * setup. A failure is logged and left for that next launch.
     */
    private suspend fun commitVault() {
        try {
            pinProtector.commit()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w("UserRepository", "The key vault was not committed: ${e.javaClass.simpleName}")
        }
    }

    /**
     * Reads the setup-complete flag written by [saveOnboardingProfile].
     */
    override suspend fun isSetupComplete(): Boolean = withContext(Dispatchers.IO) {
        userPreferences.isSetupComplete()
    }

    override suspend fun repairSetupFlag() {
        withContext(Dispatchers.IO) { userPreferences.markSetupComplete() }
    }

    /**
     * Clears the encrypted preferences: the setup flag, the biometrics choice and the settings.
     * The display name and avatar are rows of the database, which a device wipe deletes.
     */
    override suspend fun clearUserData() {
        withContext(Dispatchers.IO) {
            userPreferences.clearUserData()
        }
    }
}

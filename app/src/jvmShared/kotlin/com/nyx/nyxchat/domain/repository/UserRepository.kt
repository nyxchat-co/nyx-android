package com.nyx.nyxchat.domain.repository

import com.nyx.nyxchat.domain.model.LockScreenProfile
import com.nyx.nyxchat.domain.model.User

/**
 * Repository interface for user-related operations using domain models
 */
interface UserRepository {
    /**
     * Get the current user, the display name and avatar included.
     *
     * @throws Exception while the data keys are not open: the name and avatar are in the encrypted
     *   database. The login screen reads [getLockScreenProfile] instead.
     */
    suspend fun getCurrentUser(): User?

    /**
     * What the login screen draws on, read without the data keys, or null when setup is not
     * complete.
     */
    suspend fun getLockScreenProfile(): LockScreenProfile?

    /**
     * Update avatar
     */
    suspend fun updateAvatar(avatarUrl: String)

    /**
     * Persists the profile collected during onboarding and marks setup complete.
     *
     * Writes these values, in this order: display name and avatar (only when [avatar] is
     * non-null) to the encrypted database, the biometrics preference, and finally the
     * setup-complete flag. The flag goes last so an interrupted write leaves setup incomplete and
     * the user back on onboarding. Nothing else is written. In particular there is no user ID:
     * identity in this app is the DID each conversation was set up with. The PIN is not stored
     * here: the key vault holds its record. The data keys are open by then, since the PIN is set.
     */
    suspend fun saveOnboardingProfile(
        displayName: String,
        avatar: String?,
        biometricsEnabled: Boolean,
    )

    /**
     * Whether onboarding has been completed on this device.
     */
    suspend fun isSetupComplete(): Boolean

    /**
     * Writes the setup-complete flag again, for a device whose key vault a PIN has just opened
     * while the flag was gone: the vault is committed only once a setup has finished, so the
     * setup is finished whatever the preferences say. Nothing else is written.
     */
    suspend fun repairSetupFlag()

    /**
     * Clear the user's preferences (not the display name and avatar, which are rows of the database)
     */
    suspend fun clearUserData()
}

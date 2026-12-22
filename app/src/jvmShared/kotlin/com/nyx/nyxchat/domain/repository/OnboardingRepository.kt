package com.nyx.nyxchat.domain.repository

/**
 * Repository interface for managing temporary onboarding data during the setup flow.
 * This avoids passing sensitive data through navigation arguments.
 */
interface OnboardingRepository {
    /**
     * PIN management. What is held is the stored PIN record from
     * [com.nyx.nyxchat.domain.auth.PinProtector], never the PIN itself.
     */
    suspend fun setPin(pin: String)

    suspend fun getPin(): String?

    /**
     * Biometrics preference management
     */
    suspend fun setBiometricsEnabled(enabled: Boolean)

    suspend fun isBiometricsEnabled(): Boolean

    /**
     * User profile management
     */
    suspend fun setDisplayName(displayName: String)

    suspend fun getDisplayName(): String?

    suspend fun setAvatar(avatar: String)

    suspend fun getAvatar(): String?

    /**
     * Clear all temporary onboarding data
     */
    suspend fun clearAll()

    suspend fun clearData()
}

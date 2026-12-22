package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.domain.repository.OnboardingRepository
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Implementation of OnboardingRepository to temporarily store onboarding data during the setup flow.
 * This avoids passing sensitive data through navigation arguments.
 */
@Singleton
class OnboardingRepositoryImpl
@Inject
constructor() : OnboardingRepository {
    private var temporaryPin: String? = null
    private var temporaryBiometricsEnabled: Boolean = false
    private var temporaryDisplayName: String = ""
    private var temporaryAvatar: String = ""

    override suspend fun setPin(pin: String) {
        temporaryPin = pin
    }

    override suspend fun getPin(): String? = temporaryPin

    override suspend fun setBiometricsEnabled(enabled: Boolean) {
        temporaryBiometricsEnabled = enabled
    }

    override suspend fun isBiometricsEnabled(): Boolean = temporaryBiometricsEnabled

    override suspend fun getDisplayName(): String? = temporaryDisplayName.takeIf { it.isNotEmpty() }

    override suspend fun getAvatar(): String? = temporaryAvatar.takeIf { it.isNotEmpty() }

    override suspend fun setDisplayName(displayName: String) {
        temporaryDisplayName = displayName
    }

    override suspend fun setAvatar(avatar: String) {
        temporaryAvatar = avatar
    }

    /**
     * Clear all temporary data after onboarding is complete
     */
    override suspend fun clearData() {
        temporaryPin = null
        temporaryBiometricsEnabled = false
        temporaryDisplayName = ""
        temporaryAvatar = ""
    }

    override suspend fun clearAll() {
        clearData()
    }
}

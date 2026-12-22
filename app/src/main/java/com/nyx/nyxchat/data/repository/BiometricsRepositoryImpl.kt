package com.nyx.nyxchat.data.repository

import android.content.Context
import androidx.biometric.BiometricManager
import com.nyx.nyxchat.domain.repository.BiometricsRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Implementation of BiometricsRepository that handles Android biometric authentication.
 * Abstracts platform-specific biometric functionality.
 */
@Singleton
class BiometricsRepositoryImpl
@Inject
constructor(
    @ApplicationContext private val context: Context,
) : BiometricsRepository {
    private val biometricManager = BiometricManager.from(context)

    override suspend fun isBiometricAvailable(): Boolean = withContext(Dispatchers.IO) {
        when (biometricManager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)) {
            BiometricManager.BIOMETRIC_SUCCESS -> true
            else -> false
        }
    }

    override suspend fun canEnrollBiometric(): Boolean = withContext(Dispatchers.IO) {
        when (biometricManager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)) {
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> true
            BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE -> false
            BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE -> false
            else -> false
        }
    }
}

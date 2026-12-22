package com.nyx.nyxchat.domain.repository

/**
 * Repository interface for managing biometric authentication operations.
 * Abstracts platform-specific biometric functionality.
 */
interface BiometricsRepository {
    /**
     * Check if biometric authentication is available on the device
     */
    suspend fun isBiometricAvailable(): Boolean

    /**
     * Check if biometric hardware is available but no biometrics are enrolled
     */
    suspend fun canEnrollBiometric(): Boolean
}

package com.nyx.nyxchat.data.network.security

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.utils.logging.Logger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Validates certificate pinning configuration and provides runtime verification
 */
@Singleton
class CertificatePinningValidator
@Inject
constructor() {
    companion object {
        private const val TAG = "CertPinValidator"
    }

    /**
     * Validate that the current certificate pins are correctly configured
     * This should be called during app initialization in debug builds
     */
    fun validatePinConfiguration(): ValidationResult {
        val results = mutableListOf<DomainValidationResult>()

        CertificatePins.getAllConfigs().forEach { config ->
            val domainResult = validateDomainConfig(config)
            results.add(domainResult)

            // Log results
            if (domainResult.isValid) {
                Logger.d(TAG, "Certificate pinning valid for ${config.domain}")
            } else {
                Logger.e(TAG, "Certificate pinning INVALID for ${config.domain}: ${domainResult.errors}")
            }
        }

        return ValidationResult(
            isValid = results.all { it.isValid },
            domainResults = results,
        )
    }

    /**
     * Validate a specific domain configuration
     */
    private fun validateDomainConfig(config: CertificatePinningConfig): DomainValidationResult {
        val errors = mutableListOf<String>()
        val warnings = mutableListOf<String>()

        if (config.pins.isEmpty()) {
            errors.add("No certificate pins configured")
        }

        // Validate pin format
        config.pins.forEach { pin ->
            if (!isValidPinFormat(pin.pin)) {
                errors.add("Invalid pin format: ${pin.pin}")
            }
        }

        // Check for at least 2 pins (best practice)
        if (config.pins.size < AppConstants.Network.MAX_CERTIFICATE_PINS) {
            warnings.add(
                "Only ${config.pins.size} pin(s) configured. Best practice is to have at least ${AppConstants.Network.MAX_CERTIFICATE_PINS} pins.",
            )
        }

        return DomainValidationResult(
            domain = config.domain,
            isValid = errors.isEmpty(),
            errors = errors,
            warnings = warnings,
        )
    }

    /**
     * Validate pin format
     */
    private fun isValidPinFormat(pin: String): Boolean {
        // SHA-256 pins should be 44 characters (32 bytes base64 encoded + padding)
        return pin.startsWith("sha256/") &&
            pin.length == AppConstants.Network.CERTIFICATE_PIN_LENGTH &&
            // "sha256/" (7) + base64 (44)
            pin.endsWith("=")
    }

    /**
     * Result of overall validation
     */
    data class ValidationResult(
        val isValid: Boolean,
        val domainResults: List<DomainValidationResult>,
    )

    /**
     * Result of domain-specific validation
     */
    data class DomainValidationResult(
        val domain: String,
        val isValid: Boolean,
        val errors: List<String>,
        val warnings: List<String>,
    )
}

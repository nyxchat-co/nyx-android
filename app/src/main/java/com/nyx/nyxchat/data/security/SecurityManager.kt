package com.nyx.nyxchat.data.security

import android.content.Context
import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.data.local.preferences.SecurityPreferences
import com.nyx.nyxchat.domain.security.model.DeviceIntegrity
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Central security manager that coordinates root detection, app integrity checks,
 * and security policy enforcement
 */
@Singleton
class SecurityManager
@Inject
constructor(
    private val context: Context,
    private val rootDetector: RootDetector,
    private val appIntegrityChecker: AppIntegrityChecker,
    private val securityPreferences: SecurityPreferences,
) {
    companion object {
        private const val TAG = "SecurityManager"

        // Security check intervals
        private const val CHECK_INTERVAL_MS = 5 * 60 * 1000L // 5 minutes
    }

    private val _securityState = MutableStateFlow(SecurityState())
    val securityState: Flow<SecurityState> = _securityState.asStateFlow()

    private var lastCheckTime = 0L

    /**
     * Initialize security checks
     */
    fun initialize() {
        performSecurityChecks()
    }

    /**
     * Perform all security checks
     */
    fun performSecurityChecks(force: Boolean = false): SecurityCheckResult {
        val currentTime = System.currentTimeMillis()
        // Findings are checked again at once: the user may have just removed what was found
        if (!force && _securityState.value.isSecure && currentTime - lastCheckTime < CHECK_INTERVAL_MS) {
            return SecurityCheckResult(
                passed = _securityState.value.isSecure,
                rootDetection = null,
                integrityCheck = null,
                skipped = true,
            )
        }

        lastCheckTime = currentTime

        val rootResult = rootDetector.isDeviceRooted()

        val integrityResult = appIntegrityChecker.checkIntegrity()

        val isSecure = !rootResult.isRooted && !integrityResult.isCompromised
        val threatLevel = determineThreatLevel(rootResult, integrityResult)

        _securityState.value =
            SecurityState(
                isSecure = isSecure,
                isRooted = rootResult.isRooted,
                isCompromised = integrityResult.isCompromised,
                threatLevel = threatLevel,
                lastCheckTime = currentTime,
                rootDetails = rootResult.detectionMethods.filter { it.detected }.map { it.name },
                integrityDetails = integrityResult.checks.filter { !it.passed }.map { it.name },
                findings = buildSet {
                    if (rootResult.isRooted) add(DeviceIntegrity.Finding.ROOTED)
                    integrityResult.checks.filter { !it.passed }.forEach { add(it.finding) }
                },
            )

        logSecurityEvent(rootResult, integrityResult)

        return SecurityCheckResult(
            passed = isSecure,
            rootDetection = rootResult,
            integrityCheck = integrityResult,
            skipped = false,
        )
    }

    /**
     * Check if app should continue running based on security policy
     */
    fun shouldAllowAppUsage(): Boolean {
        val state = _securityState.value

        // In debug builds, only warn
        if (BuildConfig.DEBUG) {
            if (!state.isSecure) {
                Logger.w(TAG, "Security issues detected in debug build - normally would block")
            }
            return true
        }

        return releasePolicyAllows()
    }

    /** What a release build does with the latest findings. */
    internal fun releasePolicyAllows(): Boolean {
        val state = _securityState.value
        return when (state.threatLevel) {
            ThreatLevel.NONE -> true
            ThreatLevel.LOW -> true // Allow with warning
            ThreatLevel.MEDIUM -> securityPreferences.acknowledgedFindings().containsAll(state.findings)
            ThreatLevel.HIGH -> false
            ThreatLevel.CRITICAL -> false
        }
    }

    /**
     * Determine threat level based on detection results
     */
    private fun determineThreatLevel(
        rootResult: RootDetector.RootDetectionResult,
        integrityResult: AppIntegrityChecker.IntegrityCheckResult,
    ): ThreatLevel = when {
        // Both root and integrity compromised
        rootResult.isRooted && integrityResult.isCompromised -> ThreatLevel.CRITICAL

        // Integrity compromised (more serious)
        integrityResult.riskLevel == AppIntegrityChecker.RiskLevel.CRITICAL -> ThreatLevel.CRITICAL
        integrityResult.riskLevel == AppIntegrityChecker.RiskLevel.HIGH -> ThreatLevel.HIGH

        // Root detected with high confidence
        rootResult.isRooted && rootResult.confidence > 0.8f -> ThreatLevel.HIGH
        rootResult.isRooted && rootResult.confidence > 0.5f -> ThreatLevel.MEDIUM
        rootResult.isRooted -> ThreatLevel.LOW

        // Integrity issues
        integrityResult.riskLevel == AppIntegrityChecker.RiskLevel.MEDIUM -> ThreatLevel.MEDIUM
        integrityResult.riskLevel == AppIntegrityChecker.RiskLevel.LOW -> ThreatLevel.LOW

        else -> ThreatLevel.NONE
    }

    /**
     * Log security events for monitoring
     */
    private fun logSecurityEvent(
        rootResult: RootDetector.RootDetectionResult,
        integrityResult: AppIntegrityChecker.IntegrityCheckResult,
    ) {
        if (rootResult.isRooted) {
            Logger.w(TAG, "Root detected: ${rootResult.detectionMethods.filter { it.detected }.map { it.name }}")
        }

        if (integrityResult.isCompromised) {
            Logger.w(TAG, "Integrity compromised: ${integrityResult.checks.filter { !it.passed }.map { it.name }}")
        }

        // In production, you would send these events to your analytics/monitoring service
    }

    /**
     * Current security state
     */
    data class SecurityState(
        val isSecure: Boolean = true,
        val isRooted: Boolean = false,
        val isCompromised: Boolean = false,
        val threatLevel: ThreatLevel = ThreatLevel.NONE,
        val lastCheckTime: Long = 0,
        val rootDetails: List<String> = emptyList(),
        val integrityDetails: List<String> = emptyList(),
        val findings: Set<DeviceIntegrity.Finding> = emptySet(),
    )

    /**
     * Security check result
     */
    data class SecurityCheckResult(
        val passed: Boolean,
        val rootDetection: RootDetector.RootDetectionResult?,
        val integrityCheck: AppIntegrityChecker.IntegrityCheckResult?,
        val skipped: Boolean,
    )

    /**
     * Threat levels
     */
    enum class ThreatLevel {
        NONE, // No threats detected
        LOW, // Minor issues that can be warned about
        MEDIUM, // Moderate risk, may limit features
        HIGH, // High risk, should block sensitive features
        CRITICAL, // Critical risk, should block app usage
    }
}

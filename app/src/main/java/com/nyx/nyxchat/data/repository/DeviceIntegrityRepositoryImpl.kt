package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.local.preferences.SecurityPreferences
import com.nyx.nyxchat.data.security.SecurityManager
import com.nyx.nyxchat.di.IoDispatcher
import com.nyx.nyxchat.domain.security.model.DeviceIntegrity
import com.nyx.nyxchat.domain.security.repository.DeviceIntegrityRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [DeviceIntegrityRepository] over [SecurityManager], which runs the checks and applies the
 * security policy, and [SecurityPreferences], which holds the findings the user accepted.
 *
 * @property ioDispatcher Where the security checks run, since they fork processes and make binder
 *   calls; `Dispatchers.IO` in production, a test dispatcher in unit tests
 */
@Singleton
class DeviceIntegrityRepositoryImpl
@Inject
constructor(
    private val securityManager: SecurityManager,
    private val securityPreferences: SecurityPreferences,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : DeviceIntegrityRepository {
    // A plain map, left without distinctUntilChanged: DeviceIntegrity carries no check time, so
    // two checks with the same findings compare equal, and each of them still has to reach the
    // warning decision.
    override fun observeDeviceIntegrity(): Flow<DeviceIntegrity> = securityManager.securityState.map { it.toDomain() }

    override suspend fun checkDeviceIntegrity() {
        withContext(ioDispatcher) {
            // The findings reach observers through securityState, so the returned copy is dropped.
            securityManager.performSecurityChecks()
            Unit
        }
    }

    override fun isAppUsageAllowed(): Boolean = securityManager.shouldAllowAppUsage()

    override fun acknowledgedFindings(): Set<DeviceIntegrity.Finding> = securityPreferences.acknowledgedFindings()

    override fun acknowledgeRisk(finding: DeviceIntegrity.Finding) {
        securityPreferences.acknowledge(finding)
    }

    private fun SecurityManager.SecurityState.toDomain() = DeviceIntegrity(
        isSecure = isSecure,
        isRooted = isRooted,
        isCompromised = isCompromised,
        threatLevel = threatLevel.toDomain(),
        rootDetails = rootDetails,
        integrityDetails = integrityDetails,
        findings = findings,
    )

    private fun SecurityManager.ThreatLevel.toDomain() = when (this) {
        SecurityManager.ThreatLevel.NONE -> DeviceIntegrity.ThreatLevel.NONE
        SecurityManager.ThreatLevel.LOW -> DeviceIntegrity.ThreatLevel.LOW
        SecurityManager.ThreatLevel.MEDIUM -> DeviceIntegrity.ThreatLevel.MEDIUM
        SecurityManager.ThreatLevel.HIGH -> DeviceIntegrity.ThreatLevel.HIGH
        SecurityManager.ThreatLevel.CRITICAL -> DeviceIntegrity.ThreatLevel.CRITICAL
    }
}

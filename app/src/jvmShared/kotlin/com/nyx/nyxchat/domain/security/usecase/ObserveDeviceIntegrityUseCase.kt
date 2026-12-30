package com.nyx.nyxchat.domain.security.usecase

import com.nyx.nyxchat.domain.security.model.DeviceIntegrity
import com.nyx.nyxchat.domain.security.model.DeviceIntegrityStatus
import com.nyx.nyxchat.domain.security.repository.DeviceIntegrityRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject

/**
 * Follows the device integrity checks and decides, for each one, whether the security warning
 * has to be raised: the device is insecure and the security policy withholds use of the app.
 *
 * The policy is read as each check arrives, so an acknowledgement given in between is honoured.
 * A secure device never consults the policy.
 */
class ObserveDeviceIntegrityUseCase
@Inject
constructor(
    private val deviceIntegrityRepository: DeviceIntegrityRepository,
) {
    operator fun invoke(): Flow<DeviceIntegrityStatus> = deviceIntegrityRepository.observeDeviceIntegrity().map { integrity ->
        DeviceIntegrityStatus(
            integrity = integrity,
            requiresWarning = !integrity.isSecure && !deviceIntegrityRepository.isAppUsageAllowed(),
            pendingFindings = pendingFindings(integrity),
        )
    }

    private fun pendingFindings(integrity: DeviceIntegrity): List<DeviceIntegrity.Finding> {
        if (integrity.findings.isEmpty()) return emptyList()
        // An acknowledgement counts for nothing at high and critical
        val acknowledged = if (integrity.threatLevel >= DeviceIntegrity.ThreatLevel.HIGH) {
            emptySet()
        } else {
            deviceIntegrityRepository.acknowledgedFindings()
        }
        return (integrity.findings - acknowledged).sorted()
    }
}

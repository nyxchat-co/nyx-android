package com.nyx.nyxchat.domain.security.usecase

import com.nyx.nyxchat.domain.SyncUseCase
import com.nyx.nyxchat.domain.security.model.DeviceIntegrity
import com.nyx.nyxchat.domain.security.repository.DeviceIntegrityRepository
import javax.inject.Inject

/**
 * Records that the user accepted the finding the security warning described. Release builds then
 * let a medium-level result through once each of its findings has been accepted; high and critical
 * results keep raising the warning.
 *
 * Synchronous, so the acknowledgement is recorded before the caller hides the warning.
 */
class AcknowledgeDeviceIntegrityRiskUseCase
@Inject
constructor(
    private val deviceIntegrityRepository: DeviceIntegrityRepository,
) : SyncUseCase<DeviceIntegrity.Finding, Unit> {
    override fun invoke(params: DeviceIntegrity.Finding) {
        deviceIntegrityRepository.acknowledgeRisk(params)
    }
}

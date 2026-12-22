package com.nyx.nyxchat.domain.security.usecase

import com.nyx.nyxchat.domain.NoParamsSyncUseCase
import com.nyx.nyxchat.domain.security.repository.DeviceIntegrityRepository
import javax.inject.Inject

/**
 * Records that the user accepted the risk the security warning described. Release builds then
 * let a medium-level finding through without raising the warning again; high and critical
 * findings keep raising it.
 *
 * Synchronous, so the acknowledgement is recorded before the caller hides the warning.
 */
class AcknowledgeDeviceIntegrityRiskUseCase
@Inject
constructor(
    private val deviceIntegrityRepository: DeviceIntegrityRepository,
) : NoParamsSyncUseCase<Unit> {
    override fun invoke() {
        deviceIntegrityRepository.acknowledgeRisk()
    }
}

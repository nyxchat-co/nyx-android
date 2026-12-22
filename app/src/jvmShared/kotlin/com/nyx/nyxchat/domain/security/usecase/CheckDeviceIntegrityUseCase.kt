package com.nyx.nyxchat.domain.security.usecase

import com.nyx.nyxchat.domain.NoParamsUseCase
import com.nyx.nyxchat.domain.security.repository.DeviceIntegrityRepository
import javax.inject.Inject

/**
 * Runs root detection and the app integrity checks, unless they ran within the check interval.
 * The checks run off the caller's thread, so this is safe to call from the main thread; the
 * outcome arrives through [ObserveDeviceIntegrityUseCase].
 */
class CheckDeviceIntegrityUseCase
@Inject
constructor(
    private val deviceIntegrityRepository: DeviceIntegrityRepository,
) : NoParamsUseCase<Unit> {
    override suspend fun invoke() {
        deviceIntegrityRepository.checkDeviceIntegrity()
    }
}

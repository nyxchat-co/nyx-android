package com.nyx.nyxchat.domain.auth.usecase

import com.nyx.nyxchat.domain.NoParamsUseCase
import com.nyx.nyxchat.domain.auth.BiometricVault
import javax.inject.Inject

/**
 * Marks the biometric key for replacement without StrongBox at the next PIN login, for devices
 * whose StrongBox refuses the authorised cipher.
 */
class ScheduleBiometricRekeyUseCase
@Inject
constructor(
    private val biometricVault: BiometricVault,
) : NoParamsUseCase<Unit> {
    override suspend fun invoke() = biometricVault.scheduleRekeyWithoutStrongBox()
}

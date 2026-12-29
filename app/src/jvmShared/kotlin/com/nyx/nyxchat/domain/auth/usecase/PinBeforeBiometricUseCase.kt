package com.nyx.nyxchat.domain.auth.usecase

import com.nyx.nyxchat.domain.auth.BiometricVault
import javax.inject.Inject

/** Whether the login asks for the PIN before it offers the fingerprint ([BiometricVault.pinComesFirst]), and the PIN unlock that followed. */
class PinBeforeBiometricUseCase
@Inject
constructor(
    private val biometricVault: BiometricVault,
) {
    suspend fun isDue(): Boolean = biometricVault.pinComesFirst()

    suspend fun onUnlocked() = biometricVault.onPinCameFirst()
}

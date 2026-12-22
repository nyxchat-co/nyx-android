package com.nyx.nyxchat.domain.auth.usecase

import com.nyx.nyxchat.domain.NoParamsUseCase
import com.nyx.nyxchat.domain.auth.BiometricVault
import javax.inject.Inject

/**
 * The decrypt cipher the login prompt's `CryptoObject` wraps, or [BiometricVault.UnlockCipher.Invalidated]
 * when a new biometric enrolment killed the Keystore key. A cipher serves one prompt; the next
 * prompt asks again.
 */
class PrepareBiometricUnlockUseCase
@Inject
constructor(
    private val biometricVault: BiometricVault,
) : NoParamsUseCase<BiometricVault.UnlockCipher> {
    override suspend fun invoke(): BiometricVault.UnlockCipher = biometricVault.prepareUnlock()
}

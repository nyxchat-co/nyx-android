package com.nyx.nyxchat.domain.auth.usecase

import com.nyx.nyxchat.domain.NoParamsUseCase
import com.nyx.nyxchat.domain.auth.BiometricVault
import javax.inject.Inject

/** True when the key vault carries a biometric block: the login screen offers the prompt only then. */
class HasBiometricBlockUseCase
@Inject
constructor(
    private val biometricVault: BiometricVault,
) : NoParamsUseCase<Boolean> {
    override suspend fun invoke(): Boolean = biometricVault.hasBlock()
}

package com.nyx.nyxchat.domain.auth.usecase

import com.nyx.nyxchat.domain.NoParamsUseCase
import com.nyx.nyxchat.domain.auth.BiometricVault
import kotlinx.coroutines.CancellationException
import javax.inject.Inject

/**
 * Clears the vault's biometric block and deletes its Keystore key, when biometric unlock is turned
 * off or its key was invalidated. Throws nothing: a block that stays is harmless without the
 * preference, and the next enrolment replaces it.
 */
class RemoveBiometricBlockUseCase
@Inject
constructor(
    private val biometricVault: BiometricVault,
) : NoParamsUseCase<Unit> {
    override suspend fun invoke() {
        try {
            biometricVault.removeBlock()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Nothing to tell the user
        }
    }
}

package com.nyx.nyxchat.domain.auth.usecase

import com.nyx.nyxchat.domain.UseCase
import com.nyx.nyxchat.domain.auth.BiometricVault
import javax.crypto.Cipher
import javax.inject.Inject

/**
 * Opens the key vault with the cipher a successful biometric prompt authorised, which loads the
 * data keys into the key gate. The login that follows opens the gate.
 */
class UnlockWithBiometricUseCase
@Inject
constructor(
    private val biometricVault: BiometricVault,
) : UseCase<UnlockWithBiometricUseCase.Params, UnlockWithBiometricUseCase.Result> {
    class Params(val cipher: Cipher)

    enum class Result { Success, Invalidated, Expired, NotAuthenticated, Error }

    override suspend fun invoke(params: Params): Result = when (biometricVault.unlock(params.cipher)) {
        BiometricVault.UnlockResult.SUCCESS -> Result.Success
        BiometricVault.UnlockResult.INVALIDATED -> Result.Invalidated
        BiometricVault.UnlockResult.EXPIRED -> Result.Expired
        BiometricVault.UnlockResult.NOT_AUTHENTICATED -> Result.NotAuthenticated
        BiometricVault.UnlockResult.ERROR -> Result.Error
    }
}

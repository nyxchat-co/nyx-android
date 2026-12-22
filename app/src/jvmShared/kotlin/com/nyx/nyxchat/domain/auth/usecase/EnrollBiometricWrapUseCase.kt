package com.nyx.nyxchat.domain.auth.usecase

import com.nyx.nyxchat.domain.UseCase
import com.nyx.nyxchat.domain.auth.BiometricUnsupportedException
import com.nyx.nyxchat.domain.auth.BiometricVault
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import javax.crypto.Cipher
import javax.inject.Inject

/**
 * Wraps the data keys the key gate holds under the cipher a successful enrolment prompt
 * authorised, so the next login can open the vault with a fingerprint or face.
 */
class EnrollBiometricWrapUseCase
@Inject
constructor(
    private val biometricVault: BiometricVault,
) : UseCase<EnrollBiometricWrapUseCase.Params, EnrollBiometricWrapUseCase.Result> {
    class Params(val cipher: Cipher)

    /** [Unsupported]: this device's biometric keys do not work, and enrolment is now off for good. */
    enum class Result { Success, Error, Unsupported }

    override suspend fun invoke(params: Params): Result = try {
        biometricVault.enrol(params.cipher)
        Result.Success
    } catch (e: CancellationException) {
        throw e
    } catch (e: BiometricUnsupportedException) {
        Result.Unsupported
    } catch (e: Exception) {
        Logger.security(TAG, "Biometric enrolment failed: ${e.javaClass.simpleName}, cause ${e.cause?.javaClass?.simpleName}")
        Result.Error
    }

    private companion object {
        const val TAG = "EnrollBiometricWrap"
    }
}

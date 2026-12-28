package com.nyx.nyxchat.domain.auth.usecase

import com.nyx.nyxchat.domain.NoParamsUseCase
import com.nyx.nyxchat.domain.auth.BiometricNotNowException
import com.nyx.nyxchat.domain.auth.BiometricUnsupportedException
import com.nyx.nyxchat.domain.auth.BiometricVault
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import javax.crypto.Cipher
import javax.inject.Inject

/**
 * The encrypt cipher an enrolment prompt's `CryptoObject` wraps, generating the biometric
 * Keystore key when there is none. The prompt authorises it, and [EnrollBiometricWrapUseCase] then
 * wraps the data keys with it.
 */
class PrepareBiometricEnrolCipherUseCase
@Inject
constructor(
    private val biometricVault: BiometricVault,
) : NoParamsUseCase<PrepareBiometricEnrolCipherUseCase.Result> {
    sealed class Result {
        class Ready(val cipher: Cipher) : Result()

        data object Error : Result()

        /** Refused for the moment only: the same call can pass later. */
        data object NotNow : Result()

        /** This device's biometric keys do not work; biometric unlock cannot be turned on. */
        data object Unsupported : Result()
    }

    override suspend fun invoke(): Result = try {
        Result.Ready(biometricVault.prepareEnrol())
    } catch (e: CancellationException) {
        throw e
    } catch (e: BiometricUnsupportedException) {
        Result.Unsupported
    } catch (e: BiometricNotNowException) {
        Logger.security(TAG, "Biometric enrolment cipher refused for now")
        Result.NotNow
    } catch (e: Exception) {
        Logger.security(TAG, "Biometric enrolment cipher could not be prepared: ${e.javaClass.simpleName}")
        Result.Error
    }

    private companion object {
        const val TAG = "PrepareBiometricEnrol"
    }
}

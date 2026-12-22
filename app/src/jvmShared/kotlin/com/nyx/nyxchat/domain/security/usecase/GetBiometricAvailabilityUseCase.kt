package com.nyx.nyxchat.domain.security.usecase

import com.nyx.nyxchat.domain.NoParamsUseCase
import com.nyx.nyxchat.domain.auth.BiometricVault
import com.nyx.nyxchat.domain.repository.BiometricsRepository
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException

/**
 * Reports whether biometric unlock can be offered on this device, and if not, why.
 *
 * Settings needs all three answers, not a boolean: an enrolable device gets the "set it up in
 * your device settings" modal, a device with no sensor gets the row hidden entirely, and only
 * an enrolled device gets a live toggle.
 */
class GetBiometricAvailabilityUseCase
@Inject
constructor(
    private val biometricsRepository: BiometricsRepository,
    private val biometricVault: BiometricVault,
) : NoParamsUseCase<GetBiometricAvailabilityUseCase.Result> {
    enum class Result {
        /** Hardware present and at least one biometric enrolled — the toggle is usable. */
        AVAILABLE,

        /** Hardware present, nothing enrolled — offer to open the system enrolment screen. */
        NOT_ENROLLED,

        /** No usable sensor, or the status could not be read — hide the row. */
        UNSUPPORTED,

        /** Enrolled, but this system build's Keystore refuses biometric keys — the row says so and stays off. */
        KEYS_UNSUPPORTED,
    }

    override suspend fun invoke(): Result = try {
        when {
            biometricsRepository.isBiometricAvailable() ->
                if (biometricVault.unsupportedOnThisBuild()) Result.KEYS_UNSUPPORTED else Result.AVAILABLE
            biometricsRepository.canEnrollBiometric() -> Result.NOT_ENROLLED
            else -> Result.UNSUPPORTED
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.UNSUPPORTED
    }
}

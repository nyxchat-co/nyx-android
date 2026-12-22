package com.nyx.nyxchat.domain.auth.usecase

import com.nyx.nyxchat.domain.UseCase
import com.nyx.nyxchat.domain.auth.PinProtector
import com.nyx.nyxchat.domain.auth.model.PinPolicy
import com.nyx.nyxchat.domain.repository.OnboardingRepository
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import javax.inject.Inject

/**
 * Use case for setting up PIN during onboarding.
 *
 * [PinProtector.protect] makes the key vault for the PIN, the same vault the unlock and change-PIN
 * paths in `SecurityRepositoryImpl` open, so setup and verification always agree. It also loads the
 * data keys into the key gate and opens it, which the restore flow needs: it builds the database
 * and Navia before onboarding completes. Only the marker
 * record it returns reaches the onboarding store; nothing here keeps the PIN.
 */
class SetupPinUseCase
@Inject
constructor(
    private val onboardingRepository: OnboardingRepository,
    private val pinProtector: PinProtector,
) : UseCase<SetupPinUseCase.Params, SetupPinUseCase.Result> {
    data class Params(
        val pin: String,
    ) {
        /** Keeps the PIN out of logs and crash reports. */
        override fun toString(): String = "Params(pin=<${pin.length} characters>)"
    }

    sealed class Result {
        object Success : Result()

        data class Error(val message: String) : Result()
    }

    override suspend fun invoke(params: Params): Result {
        return try {
            // Validate PIN
            if (!PinPolicy.isValid(params.pin)) {
                return Result.Error("PIN must be ${PinPolicy.LENGTH} digits")
            }

            // Protect the PIN before saving. A Keystore error's own message is not echoed: nothing
            // thrown from the PIN path belongs in a UI string.
            val pinRecord =
                try {
                    pinProtector.protect(params.pin)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // The type only: a throwable passed to Logger skips its sanitiser
                    Logger.security(TAG, "PIN setup could not make the vault: ${e.javaClass.simpleName}, cause ${e.cause?.javaClass?.simpleName}")
                    return Result.Error("Failed to setup PIN")
                }

            onboardingRepository.setPin(pinRecord)

            Result.Success
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.Error(e.message ?: "Failed to setup PIN")
        }
    }

    private companion object {
        const val TAG = "SetupPinUseCase"
    }
}

package com.nyx.nyxchat.domain.security.usecase

import com.nyx.nyxchat.domain.UseCase
import com.nyx.nyxchat.domain.auth.model.PinPolicy
import com.nyx.nyxchat.domain.repository.PinChange
import com.nyx.nyxchat.domain.repository.SecurityRepository
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException

/**
 * Replaces the stored PIN, re-verifying the current one first.
 *
 * Distinct from [com.nyx.nyxchat.domain.auth.usecase.SetupPinUseCase], which writes into the
 * volatile onboarding scratch store and is only meaningful mid-setup. This one goes through
 * [SecurityRepository.updatePin], which hashes and persists.
 *
 * The current PIN is re-checked inside the repository even though the Settings flow has already
 * validated it through [com.nyx.nyxchat.domain.auth.usecase.ValidatePinUseCase]: the two checks
 * are separated by however long the user spends typing a new PIN, and the write must not be
 * reachable without the current secret.
 */
class ChangePinUseCase
@Inject
constructor(
    private val securityRepository: SecurityRepository,
) : UseCase<ChangePinUseCase.Params, ChangePinUseCase.Result> {
    data class Params(
        val currentPin: String,
        val newPin: String,
    ) {
        /** Keeps both PINs out of logs and crash reports. */
        override fun toString(): String = "Params(currentPin=<${currentPin.length} characters>, newPin=<${newPin.length} characters>)"
    }

    sealed class Result {
        /** The PIN changed. [duressPinCleared] is true when a duress PIN was set and a PIN change turned it off. */
        data class Success(val duressPinCleared: Boolean) : Result()

        /** The supplied current PIN no longer matches what is stored. */
        data object IncorrectCurrentPin : Result()

        /** The new PIN is not one [PinPolicy] accepts. */
        data object InvalidNewPin : Result()

        /** The new PIN is the one already in use, so changing it would achieve nothing. */
        data object SameAsCurrentPin : Result()

        data class Error(val message: String) : Result()
    }

    override suspend fun invoke(params: Params): Result = try {
        when {
            !params.newPin.isValidPin() -> Result.InvalidNewPin
            params.newPin == params.currentPin -> Result.SameAsCurrentPin
            else -> when (securityRepository.updatePin(params.currentPin, params.newPin)) {
                PinChange.CHANGED -> Result.Success(duressPinCleared = false)
                PinChange.CHANGED_DURESS_PIN_CLEARED -> Result.Success(duressPinCleared = true)
                PinChange.INCORRECT_CURRENT -> Result.IncorrectCurrentPin
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // Deliberately does not echo the exception message: anything thrown from the PIN path
        // could carry key material or the entered digits into a UI string.
        Result.Error("Failed to change the PIN")
    }

    private fun String.isValidPin(): Boolean = PinPolicy.isValid(this)
}

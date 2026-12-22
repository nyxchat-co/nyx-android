package com.nyx.nyxchat.domain.security.usecase

import com.nyx.nyxchat.domain.UseCase
import com.nyx.nyxchat.domain.auth.model.PinPolicy
import com.nyx.nyxchat.domain.repository.DuressPinChange
import com.nyx.nyxchat.domain.repository.SecurityRepository
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException

/**
 * Sets the duress PIN: a second PIN that erases the app on this phone when it is typed where a PIN
 * is checked. The current PIN is re-verified by the repository, and counts toward the same lockout
 * as any PIN.
 *
 * The checks here are the cheap ones, so a PIN that cannot be right never costs an attempt: the
 * duress PIN must be a PIN [PinPolicy] accepts and not equal to the current PIN. The vault makes the check that holds (it compares what the two
 * PINs derive, so two spellings of one string count as one).
 */
class SetDuressPinUseCase
@Inject
constructor(
    private val securityRepository: SecurityRepository,
) : UseCase<SetDuressPinUseCase.Params, SetDuressPinUseCase.Result> {
    data class Params(
        val currentPin: String,
        val duressPin: String,
    ) {
        /** Keeps both PINs out of logs and crash reports. */
        override fun toString(): String = "Params(currentPin=<${currentPin.length} characters>, duressPin=<${duressPin.length} characters>)"
    }

    sealed class Result {
        data object Success : Result()

        /** The supplied current PIN does not match, or the attempts are locked out. */
        data object IncorrectCurrentPin : Result()

        /** The duress PIN is the PIN itself. */
        data object SameAsPin : Result()

        /** The duress PIN is not one [PinPolicy] accepts. */
        data object InvalidPin : Result()

        data class Error(val message: String) : Result()
    }

    override suspend fun invoke(params: Params): Result = try {
        when {
            !PinPolicy.isValid(params.duressPin) -> Result.InvalidPin
            params.duressPin == params.currentPin -> Result.SameAsPin
            else -> when (securityRepository.setDuressPin(params.currentPin, params.duressPin)) {
                DuressPinChange.DONE -> Result.Success
                DuressPinChange.INCORRECT_CURRENT -> Result.IncorrectCurrentPin
                DuressPinChange.SAME_AS_PIN -> Result.SameAsPin
                DuressPinChange.INVALID -> Result.InvalidPin
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // Deliberately does not echo the exception message, as ChangePinUseCase does
        Result.Error("Failed to set the duress PIN")
    }
}

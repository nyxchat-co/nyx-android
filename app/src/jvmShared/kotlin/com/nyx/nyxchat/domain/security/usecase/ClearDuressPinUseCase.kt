package com.nyx.nyxchat.domain.security.usecase

import com.nyx.nyxchat.domain.UseCase
import com.nyx.nyxchat.domain.repository.DuressPinChange
import com.nyx.nyxchat.domain.repository.SecurityRepository
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException

/** Turns the duress PIN off, re-verifying the current PIN first, as [SetDuressPinUseCase] does. */
class ClearDuressPinUseCase
@Inject
constructor(
    private val securityRepository: SecurityRepository,
) : UseCase<ClearDuressPinUseCase.Params, ClearDuressPinUseCase.Result> {
    data class Params(
        val currentPin: String,
    ) {
        /** Keeps the PIN out of logs and crash reports. */
        override fun toString(): String = "Params(currentPin=<${currentPin.length} characters>)"
    }

    sealed class Result {
        data object Success : Result()

        /** The supplied current PIN does not match, or the attempts are locked out. */
        data object IncorrectCurrentPin : Result()

        data class Error(val message: String) : Result()
    }

    override suspend fun invoke(params: Params): Result = try {
        when (securityRepository.clearDuressPin(params.currentPin)) {
            DuressPinChange.DONE -> Result.Success
            DuressPinChange.INCORRECT_CURRENT -> Result.IncorrectCurrentPin
            // Not answers to a clear; a failure all the same
            DuressPinChange.SAME_AS_PIN, DuressPinChange.INVALID -> Result.Error("Failed to turn off the duress PIN")
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.Error("Failed to turn off the duress PIN")
    }
}

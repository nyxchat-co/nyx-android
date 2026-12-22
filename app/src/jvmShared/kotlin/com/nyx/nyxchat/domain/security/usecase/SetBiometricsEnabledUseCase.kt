package com.nyx.nyxchat.domain.security.usecase

import com.nyx.nyxchat.domain.UseCase
import com.nyx.nyxchat.domain.repository.SecurityRepository
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException

/**
 * Turns biometric unlock on or off for an already set-up account.
 *
 * Distinct from [com.nyx.nyxchat.domain.auth.usecase.EnableBiometricsUseCase], which records the
 * choice in the in-memory onboarding scratch store so it can be committed once setup finishes.
 * Calling that one from Settings would look like it worked and be gone at the next process
 * death. This one writes through [SecurityRepository] to encrypted preferences.
 */
class SetBiometricsEnabledUseCase
@Inject
constructor(
    private val securityRepository: SecurityRepository,
) : UseCase<SetBiometricsEnabledUseCase.Params, SetBiometricsEnabledUseCase.Result> {
    data class Params(
        val enabled: Boolean,
    )

    sealed class Result {
        data object Success : Result()

        data class Error(val message: String) : Result()
    }

    override suspend fun invoke(params: Params): Result = try {
        securityRepository.setBiometricsEnabled(params.enabled)
        Result.Success
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.Error(e.message ?: "Failed to update the biometric unlock preference")
    }
}

package com.nyx.nyxchat.domain.auth.usecase

import com.nyx.nyxchat.domain.UseCase
import com.nyx.nyxchat.domain.repository.OnboardingRepository
import javax.inject.Inject

/**
 * Use case for enabling biometrics during onboarding
 */
class EnableBiometricsUseCase
@Inject
constructor(
    private val onboardingRepository: OnboardingRepository,
) : UseCase<EnableBiometricsUseCase.Params, EnableBiometricsUseCase.Result> {
    data class Params(
        val enableBiometrics: Boolean,
    )

    sealed class Result {
        object Success : Result()

        data class Error(val message: String) : Result()
    }

    override suspend fun invoke(params: Params): Result = try {
        onboardingRepository.setBiometricsEnabled(params.enableBiometrics)
        Result.Success
    } catch (e: Exception) {
        Result.Error(e.message ?: "Failed to update biometrics preference")
    }
}

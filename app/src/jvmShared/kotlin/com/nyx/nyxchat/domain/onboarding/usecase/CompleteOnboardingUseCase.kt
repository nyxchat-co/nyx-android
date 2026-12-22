package com.nyx.nyxchat.domain.onboarding.usecase

import com.nyx.nyxchat.domain.NoParamsUseCase
import com.nyx.nyxchat.domain.repository.OnboardingRepository
import com.nyx.nyxchat.domain.repository.UserRepository
import kotlinx.coroutines.CancellationException
import javax.inject.Inject

/**
 * Use case for completing the onboarding process
 * Transfers all temporary onboarding data to permanent storage
 */
class CompleteOnboardingUseCase
@Inject
constructor(
    private val onboardingRepository: OnboardingRepository,
    private val userRepository: UserRepository,
) : NoParamsUseCase<CompleteOnboardingUseCase.Result> {
    sealed class Result {
        object Success : Result()

        data class Error(val message: String) : Result()
    }

    override suspend fun invoke(): Result {
        return try {
            val displayName = onboardingRepository.getDisplayName()
            val avatar = onboardingRepository.getAvatar()
            val pin = onboardingRepository.getPin()
            val biometricsEnabled = onboardingRepository.isBiometricsEnabled()

            // Validate required data
            if (displayName.isNullOrBlank()) {
                return Result.Error("Display name is required")
            }
            if (pin.isNullOrEmpty()) {
                return Result.Error("PIN is required")
            }

            userRepository.saveOnboardingProfile(
                displayName = displayName,
                avatar = avatar,
                biometricsEnabled = biometricsEnabled,
            )

            onboardingRepository.clearAll()

            Result.Success
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.Error(e.message ?: "Failed to complete onboarding")
        }
    }
}

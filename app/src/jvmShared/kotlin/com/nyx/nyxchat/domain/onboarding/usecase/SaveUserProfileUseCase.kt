package com.nyx.nyxchat.domain.onboarding.usecase

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.domain.UseCase
import com.nyx.nyxchat.domain.repository.OnboardingRepository
import javax.inject.Inject

/**
 * Use case for saving user profile during onboarding
 */
class SaveUserProfileUseCase
@Inject
constructor(
    private val onboardingRepository: OnboardingRepository,
) : UseCase<SaveUserProfileUseCase.Params, SaveUserProfileUseCase.Result> {
    data class Params(
        val displayName: String,
        val avatar: String?,
    )

    sealed class Result {
        object Success : Result()

        data class Error(val message: String) : Result()
    }

    override suspend fun invoke(params: Params): Result {
        return try {
            // Validate display name
            if (params.displayName.isBlank()) {
                return Result.Error("Display name cannot be empty")
            }

            if (params.displayName.length > AppConstants.Validation.MAX_DISPLAY_NAME_LENGTH) {
                return Result.Error("Display name is too long")
            }

            onboardingRepository.setDisplayName(params.displayName.trim())
            params.avatar?.let { onboardingRepository.setAvatar(it) }

            Result.Success
        } catch (e: Exception) {
            Result.Error(e.message ?: "Failed to save user profile")
        }
    }
}

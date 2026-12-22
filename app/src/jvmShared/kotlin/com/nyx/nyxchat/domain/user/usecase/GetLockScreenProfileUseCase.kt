package com.nyx.nyxchat.domain.user.usecase

import com.nyx.nyxchat.domain.NoParamsUseCase
import com.nyx.nyxchat.domain.model.LockScreenProfile
import com.nyx.nyxchat.domain.repository.UserRepository
import javax.inject.Inject

/**
 * Gets what the login screen may read before the PIN: whether biometrics unlock the app. Never the
 * display name or avatar, which [GetUserProfileUseCase] reads once the data keys are open.
 */
class GetLockScreenProfileUseCase
@Inject
constructor(
    private val userRepository: UserRepository,
) : NoParamsUseCase<GetLockScreenProfileUseCase.Result> {
    sealed class Result {
        data class Success(val profile: LockScreenProfile) : Result()

        object NoUser : Result()
    }

    override suspend fun invoke(): Result = userRepository.getLockScreenProfile()?.let { Result.Success(it) } ?: Result.NoUser
}

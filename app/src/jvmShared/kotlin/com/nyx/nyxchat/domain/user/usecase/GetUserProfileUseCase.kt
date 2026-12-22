package com.nyx.nyxchat.domain.user.usecase

import com.nyx.nyxchat.domain.NoParamsUseCase
import com.nyx.nyxchat.domain.model.User
import com.nyx.nyxchat.domain.repository.UserRepository
import javax.inject.Inject

/**
 * Use case for getting the current user's profile
 * Now returns the full User domain model
 */
class GetUserProfileUseCase
@Inject
constructor(
    private val userRepository: UserRepository,
) : NoParamsUseCase<GetUserProfileUseCase.Result> {
    sealed class Result {
        data class Success(val user: User) : Result()

        object NoUser : Result()
    }

    override suspend fun invoke(): Result {
        val user = userRepository.getCurrentUser()
        return if (user != null) {
            Result.Success(user)
        } else {
            Result.NoUser
        }
    }
}

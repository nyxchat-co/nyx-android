package com.nyx.nyxchat.domain.onboarding.usecase

import com.nyx.nyxchat.domain.NoParamsUseCase
import com.nyx.nyxchat.domain.repository.UserRepository
import javax.inject.Inject

/**
 * Whether onboarding has finished on this device: a read of the stored flag and nothing else.
 * Unlike [GetStartDestinationUseCase] it wipes and restarts nothing, so an entry point that
 * anyone can start may use it.
 */
class IsSetupCompleteUseCase @Inject constructor(
    private val userRepository: UserRepository,
) : NoParamsUseCase<Boolean> {
    override suspend fun invoke(): Boolean = userRepository.isSetupComplete()
}

package com.nyx.nyxchat.domain.push.usecase

import com.nyx.nyxchat.domain.NoParamsUseCase
import com.nyx.nyxchat.domain.push.repository.PushRegistrationRepository
import javax.inject.Inject

/** Takes the push registration off the mediator, keeping the person's choice and the credentials, as the main socket closes for want of a main-bound DID. */
class UnregisterPushOnMediatorUseCase @Inject constructor(
    private val repository: PushRegistrationRepository,
) : NoParamsUseCase<Unit> {
    override suspend fun invoke() = repository.unregisterOnMediator()
}

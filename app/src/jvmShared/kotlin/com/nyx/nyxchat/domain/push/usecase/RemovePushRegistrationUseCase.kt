package com.nyx.nyxchat.domain.push.usecase

import com.nyx.nyxchat.domain.NoParamsUseCase
import com.nyx.nyxchat.domain.push.repository.PushRegistrationRepository
import javax.inject.Inject

/**
 * Takes this install's push registration away at logout (`docs/protocols/push.md`, "Registration"): the
 * unregister while the socket is up, then the FCM token, the Firebase Installation, both device
 * push keys and the push state. `AuthenticationStateManager` runs it before the session ends.
 */
class RemovePushRegistrationUseCase
@Inject
constructor(
    private val repository: PushRegistrationRepository,
) : NoParamsUseCase<Unit> {
    override suspend fun invoke() = repository.removeRegistration()
}

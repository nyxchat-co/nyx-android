package com.nyx.nyxchat.domain.push.usecase

import com.nyx.nyxchat.domain.NoParamsUseCase
import com.nyx.nyxchat.domain.push.repository.PushRegistrationRepository
import javax.inject.Inject

/**
 * Registers, refreshes or unregisters this install's push registration on an authenticated
 * connection (`docs/protocols/push.md`, "Registration"). `WebSocketInitializer` runs it each time a
 * connection is authenticated, so it runs only inside a session a PIN opened.
 */
class SyncPushRegistrationUseCase
@Inject
constructor(
    private val repository: PushRegistrationRepository,
) : NoParamsUseCase<Unit> {
    override suspend fun invoke() = repository.syncOnConnection()
}

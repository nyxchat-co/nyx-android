package com.nyx.nyxchat.domain.auth.usecase

import com.nyx.nyxchat.domain.NoParamsUseCase
import com.nyx.nyxchat.domain.repository.SecurityRepository
import javax.inject.Inject

/**
 * Use case for ending a PIN lockout in its last second.
 *
 * The login screen's countdown calls it as the lockout runs out, so the PIN typed next is
 * checked. The failed-attempt counts stay, so the next lockout is the next step of the ladder.
 */
class ClearExpiredLockoutUseCase
@Inject
constructor(
    private val securityRepository: SecurityRepository,
) : NoParamsUseCase<Unit> {
    /**
     * Ends the lockout if it is in its last second; otherwise changes nothing.
     */
    override suspend fun invoke() {
        securityRepository.clearExpiredLockout()
    }
}

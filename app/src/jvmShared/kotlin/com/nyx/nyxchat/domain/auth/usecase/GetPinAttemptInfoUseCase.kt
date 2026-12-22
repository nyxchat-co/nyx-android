package com.nyx.nyxchat.domain.auth.usecase

import com.nyx.nyxchat.domain.auth.model.PinAttemptInfo
import com.nyx.nyxchat.domain.repository.SecurityRepository
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject

/**
 * Use case for getting PIN attempt information and lockout status.
 *
 * This use case abstracts the PIN attempt tracking functionality,
 * providing the UI layer with the information it needs to display
 * lockout status without directly depending on data layer components.
 */
class GetPinAttemptInfoUseCase
@Inject
constructor(
    private val securityRepository: SecurityRepository,
) {
    /**
     * Gets a flow of current PIN attempt information.
     *
     * @return Flow that emits updated attempt information
     */
    operator fun invoke(): Flow<PinAttemptInfo> = securityRepository.getPinAttemptInfo()
}

package com.nyx.nyxchat.domain.security.usecase

import com.nyx.nyxchat.domain.repository.SecurityRepository
import javax.inject.Inject

/** The notice that the vault's move to another key turned the duress PIN off: whether it is due, and its confirmation. */
class DuressPinDroppedUseCase
@Inject
constructor(
    private val securityRepository: SecurityRepository,
) {
    suspend fun isDue(): Boolean = securityRepository.isDuressPinDropped()

    suspend fun confirm() = securityRepository.acknowledgeDuressPinDropped()
}

package com.nyx.nyxchat.domain.security.usecase

import com.nyx.nyxchat.domain.NoParamsUseCase
import com.nyx.nyxchat.domain.repository.SecurityRepository
import javax.inject.Inject

/**
 * Whether a duress PIN is set. The vault answers only while the session holds the data keys, so
 * ask it after a PIN step-up; with no keys the answer is false, whatever is set.
 */
class GetDuressPinStatusUseCase
@Inject
constructor(
    private val securityRepository: SecurityRepository,
) : NoParamsUseCase<Boolean> {
    override suspend fun invoke(): Boolean = securityRepository.isDuressPinSet()
}

package com.nyx.nyxchat.domain.wake.usecase

import com.nyx.nyxchat.domain.wake.repository.StayConnectedRepository
import javax.inject.Inject

/** Turns staying connected on or off. */
class SetStayConnectedUseCase @Inject constructor(private val repository: StayConnectedRepository) {
    suspend operator fun invoke(enabled: Boolean) = repository.set(enabled)
}

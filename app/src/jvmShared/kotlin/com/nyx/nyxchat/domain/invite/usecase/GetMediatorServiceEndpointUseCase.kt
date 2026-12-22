package com.nyx.nyxchat.domain.invite.usecase

import com.nyx.nyxchat.domain.repository.MediatorEndpointRepository
import javax.inject.Inject

/**
 * Returns the service endpoint written into the DIDs this device mints for the mediator
 * ([GeneratePairwiseDidUseCase]), or null when the build has no mediator URL.
 */
class GetMediatorServiceEndpointUseCase @Inject constructor(
    private val mediatorEndpointRepository: MediatorEndpointRepository,
) {
    operator fun invoke(): String? = mediatorEndpointRepository.getServiceEndpoint()
}

package com.nyx.nyxchat.domain.invite.usecase

import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.repository.NaviaRepository
import javax.inject.Inject

/**
 * Generates the pairwise DID this device uses with one contact: a fresh DID, separate from the
 * server DID the WebSocket authenticates with, whose DIDComm service routes through the mediator.
 */
class GeneratePairwiseDidUseCase @Inject constructor(
    private val naviaRepository: NaviaRepository,
) {
    /**
     * @param serviceEndpoint the mediator URI written into the DID's service.
     * @param routingKeys the mediator keys messages to this DID are forwarded through.
     * @return the generated DID, or the error Navia reported.
     */
    suspend operator fun invoke(serviceEndpoint: String, routingKeys: List<String>): Result<String> = naviaRepository.generateDID(
        serviceEndpoint = serviceEndpoint,
        routingKeys = routingKeys,
    )
}

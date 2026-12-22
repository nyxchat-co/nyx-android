package com.nyx.nyxchat.domain.websocket.usecase

import com.nyx.nyxchat.domain.repository.MediatorDidRepository
import javax.inject.Inject

/**
 * Returns this device's own mediator DID (the "server DID" the WebSocket authenticates with),
 * or null until one has been generated.
 * Throws while the data keys are not open: the DID is in the encrypted database.
 */
class GetServerDidUseCase @Inject constructor(
    private val mediatorDidRepository: MediatorDidRepository,
) {
    suspend operator fun invoke(): String? = mediatorDidRepository.getOwnMediatorDid()
}

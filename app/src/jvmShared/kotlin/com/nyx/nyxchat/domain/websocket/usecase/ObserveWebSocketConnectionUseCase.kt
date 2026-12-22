package com.nyx.nyxchat.domain.websocket.usecase

import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.repository.canSendFrom
import com.nyx.nyxchat.domain.whistle.ReceiveDidFactory
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

/**
 * Use case for observing WebSocket connection state
 */
class ObserveWebSocketConnectionUseCase
@Inject
constructor(
    private val webSocketRepository: WebSocketRepository,
    private val receiveDids: ReceiveDidFactory,
) {
    /**
     * Returns a StateFlow that emits the current connection state
     */
    operator fun invoke(): StateFlow<Boolean> = webSocketRepository.isConnected

    /**
     * Whether a frame can leave now. With the maximum anonymity mode on the main socket stays closed once no DID needs it,
     * and a mailbox dials on its own, so a route to any mailbox is as good as the main socket.
     */
    suspend fun canSend(): Boolean = webSocketRepository.isConnected.value || (receiveDids.usesMailboxes() && webSocketRepository.canSendFrom(null))
}

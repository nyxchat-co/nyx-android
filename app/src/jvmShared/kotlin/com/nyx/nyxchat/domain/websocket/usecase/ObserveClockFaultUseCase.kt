package com.nyx.nyxchat.domain.websocket.usecase

import com.nyx.nyxchat.domain.repository.WebSocketRepository
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

/**
 * Use case for observing whether this phone's clock looks wrong
 * ([WebSocketRepository.clockFault]).
 */
class ObserveClockFaultUseCase
@Inject
constructor(
    private val webSocketRepository: WebSocketRepository,
) {
    /** True from the first frame that fails the time check until a frame passes it. */
    operator fun invoke(): StateFlow<Boolean> = webSocketRepository.clockFault
}

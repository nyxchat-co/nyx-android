package com.nyx.nyxchat.domain.websocket.usecase

import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.version.model.SoftUpdate
import com.nyx.nyxchat.domain.websocket.model.UpdateRequired
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

/**
 * Use case for observing why the mediator refuses this build's sends, if it does
 * ([WebSocketRepository.updateRequired]).
 */
class ObserveUpdateRequiredUseCase
@Inject
constructor(
    private val webSocketRepository: WebSocketRepository,
) {
    /** Null while the mediator takes this build's forwards. */
    operator fun invoke(): StateFlow<UpdateRequired?> = webSocketRepository.updateRequired
}

/** Use case for observing the newer build the mediator announces, if it does ([WebSocketRepository.softUpdate]). */
class ObserveSoftUpdateUseCase
@Inject
constructor(
    private val webSocketRepository: WebSocketRepository,
) {
    /** Null while the mediator announces no newer build. */
    operator fun invoke(): StateFlow<SoftUpdate?> = webSocketRepository.softUpdate
}

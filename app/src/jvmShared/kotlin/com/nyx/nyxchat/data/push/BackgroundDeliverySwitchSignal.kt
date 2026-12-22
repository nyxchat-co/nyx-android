package com.nyx.nyxchat.data.push

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The moments push goes from off to a transport, as [PushRegistrar] moves it,
 * for [BackgroundDeliverySettingRepositoryImpl] to hand out as
 * [com.nyx.nyxchat.domain.push.repository.BackgroundDeliverySettingRepository.turnedOn]. One
 * signal is kept for a collector that is busy; nothing is replayed to a later one.
 */
@Singleton
class BackgroundDeliverySwitchSignal
@Inject
constructor() {
    private val signals = MutableSharedFlow<Unit>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    val turnedOn: Flow<Unit> = signals.asSharedFlow()

    fun signalTurnedOn() {
        signals.tryEmit(Unit)
    }
}

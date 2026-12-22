package com.nyx.nyxchat.data.push

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What the UnifiedPush distributor answered, as [PushWakeHandler] records it, in two signals. One
 * signal of each is kept for a collector that is busy; nothing is replayed to a later one, so a
 * collector reads the push state after each signal, which already holds what was recorded.
 *
 * - [changes]: an answer came, whether or not it recorded anything: an endpoint, a failed
 *   registration or a lost distributor. [UnifiedPushTransport] ends its wait for an endpoint on it.
 * - [recorded]: an answer changed the push state, and a registration or an unregister may be owed
 *   because of it. [PushRegistrar] runs a sync on it. A failed registration or an endpoint without
 *   usable keys records nothing, so it never starts one: a sync that asked the distributor again
 *   would be answered by the same failure, and so on without end.
 *
 * Dependency-free on purpose: the UnifiedPush service builds it before any PIN.
 */
@Singleton
class PushEndpointSignal
@Inject
constructor() {
    private val signals = MutableSharedFlow<Unit>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    private val recordings = MutableSharedFlow<Unit>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    val changes: SharedFlow<Unit> = signals.asSharedFlow()

    val recorded: SharedFlow<Unit> = recordings.asSharedFlow()

    /** An answer came; [recorded] says whether it changed the state. */
    fun signalAnswered(recorded: Boolean) {
        if (recorded) recordings.tryEmit(Unit)
        signals.tryEmit(Unit)
    }
}

package com.nyx.nyxchat.data.push

import com.nyx.nyxchat.di.IoDispatcher
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import javax.inject.Inject

/**
 * [PushTransportClient] for UnifiedPush, over [UnifiedPushGateway] (the connector) and the push
 * state, where [PushWakeHandler.onNewEndpoint] records the endpoint the distributor hands out.
 *
 * Available while the chosen distributor is installed. It contacts no server: the connector talks
 * to the distributor app by local IPC, and Google is not involved. What it registers is the
 * endpoint, the WebPush keys the connector holds for it, and the mediator's VAPID key that the
 * distributor pins the endpoint to.
 *
 * Every call runs one at a time. Constructing it touches nothing.
 */
class UnifiedPushTransport internal constructor(
    private val gateway: UnifiedPushGateway,
    private val store: PushStateStore,
    private val endpointSignal: PushEndpointSignal,
    private val ioDispatcher: CoroutineDispatcher,
    private val waitMillis: Long,
) : PushTransportClient {
    @Inject
    constructor(
        gateway: UnifiedPushGateway,
        store: PushStateStore,
        endpointSignal: PushEndpointSignal,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
    ) : this(gateway, store, endpointSignal, ioDispatcher, ENDPOINT_WAIT_MS)

    companion object {
        /** How long a registration waits for the distributor's endpoint. */
        const val ENDPOINT_WAIT_MS = 10_000L
    }

    override val kind: PushTransportKind = PushTransportKind.UNIFIED_PUSH

    private val mutex = Mutex()

    override fun isAvailable(): Boolean {
        val chosen = gateway.savedDistributor() ?: return false
        return chosen in gateway.distributors()
    }

    /**
     * The recorded endpoint when it was made for [vapid], and else a registration with the
     * distributor, waiting up to [ENDPOINT_WAIT_MS] for its answer.
     */
    override suspend fun credential(vapid: String?): PushCredential = mutex.withLock {
        withContext(ioDispatcher) {
            val vapidKey = requireNotNull(vapid) { "UnifiedPush needs the mediator's VAPID key" }
            recorded(vapidKey) ?: registerLocked(vapidKey)
        }
    }

    /** Unregisters from the distributor, chooses it again and registers anew, for an endpoint the mediator refused. */
    override suspend fun replace(vapid: String?): PushCredential = mutex.withLock {
        withContext(ioDispatcher) {
            val vapidKey = requireNotNull(vapid) { "UnifiedPush needs the mediator's VAPID key" }
            val chosen = checkNotNull(gateway.savedDistributor()) { "No distributor chosen" }
            gateway.unregister()
            gateway.select(chosen)
            registerLocked(vapidKey)
        }
    }

    /** Unregisters from the distributor and forgets it, and drops the endpoint and its keys from the state while UnifiedPush is selected. */
    override suspend fun deleteAll() {
        mutex.withLock {
            withContext(ioDispatcher) {
                gateway.unregister()
                store.update { state ->
                    if (state.transport == PushTransportKind.UNIFIED_PUSH) state.copy(token = null, webPush = null, vapid = null) else state
                }
            }
        }
    }

    private fun recorded(vapid: String): PushCredential? {
        val state = store.read()
        val endpoint = state.token
        val keys = state.webPush
        return if (state.transport == PushTransportKind.UNIFIED_PUSH && endpoint != null && keys != null && state.vapid == vapid) {
            PushCredential.WebPush(endpoint, keys)
        } else {
            null
        }
    }

    /**
     * Forgets the recorded endpoint, asks the distributor for one made for [vapid] and waits for
     * its answer, which [PushWakeHandler] records and signals. Subscribing comes before the
     * request, so an answer is never missed.
     */
    private suspend fun registerLocked(vapid: String): PushCredential {
        store.update { state ->
            if (state.transport == PushTransportKind.UNIFIED_PUSH) state.copy(token = null, webPush = null, vapid = vapid) else state
        }
        withTimeoutOrNull(waitMillis) {
            endpointSignal.changes.onSubscription { gateway.register(vapid) }.first()
        }
        return recorded(vapid) ?: throw IOException("The distributor gave no endpoint")
    }
}

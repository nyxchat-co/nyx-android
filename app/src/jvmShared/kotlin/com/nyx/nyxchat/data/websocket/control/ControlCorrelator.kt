package com.nyx.nyxchat.data.websocket.control

import com.nyx.nyxchat.domain.websocket.model.ControlResult
import com.nyx.nyxchat.domain.websocket.model.NackCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The control plane's state: the authenticated connection with its session, and the control
 * requests waiting for their answer (`docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle").
 *
 * `WebSocketManager` and `FrameDecoder` feed it: it publishes a connection as it authenticates, ends it with the
 * socket, and hands over the mediator's direct ACKs, NACKs and content replies, each tagged with
 * the connection it arrived on. `MediatorControlClient` registers a waiter per request and reads the
 * connection. It has no dependencies, like `AckTracker`, so both can inject it.
 *
 * A waiter belongs to the connection its request was written on, and only an answer that arrived
 * on that connection completes it: an ACK or a NACK naming its id in `body.ids`, or a content reply
 * naming it as `body.request_id`. A waiter completes once, so a request has one answer, and an
 * answer that names nothing pending changes nothing.
 */
@Singleton
class ControlCorrelator @Inject constructor() {

    private val _connection = MutableStateFlow<MediatorConnection?>(null)

    /** The authenticated connection, or null while there is none. */
    val connection: StateFlow<MediatorConnection?> = _connection.asStateFlow()

    /** One request waiting for its answer, on the connection [connectionId]. */
    private class Waiter(val connectionId: Int, val answer: CompletableDeferred<ControlResult>)

    private val waiters = ConcurrentHashMap<String, Waiter>()

    /** Number of requests waiting for their answer. For diagnostics and tests. */
    val pendingCount: Int
        get() = waiters.size

    /**
     * The connection [connectionId] has authenticated, with the [session] its AUTH ACK carried, or
     * none from a mediator before the mediator 1.2.8. Replaces the connection on record.
     */
    fun onAuthenticated(connectionId: Int, session: MediatorSession?) {
        _connection.value = MediatorConnection(id = connectionId, session = session)
    }

    /**
     * Registers a waiter for the request [id] about to be written on the connection [connectionId].
     * Called before the write, as an answer can land before the write returns.
     *
     * @return the waiter, which completes with [ControlResult.Acked], [ControlResult.Nacked],
     *   [ControlResult.Replied] or [ControlResult.ConnectionLost]; or null when a request with the
     *   same id is still waiting, which then keeps its waiter
     */
    fun register(connectionId: Int, id: String): CompletableDeferred<ControlResult>? {
        val waiter = Waiter(connectionId, CompletableDeferred())
        return if (waiters.putIfAbsent(id, waiter) == null) waiter.answer else null
    }

    /** Drops [answer], the waiter registered for [id], without completing it. A later registration of the same id keeps its own. */
    fun unregister(id: String, answer: CompletableDeferred<ControlResult>) {
        waiters.computeIfPresent(id) { _, waiter -> waiter.takeUnless { it.answer === answer } }
    }

    /**
     * The mediator ACKed [ids] on the connection [connectionId].
     *
     * @return how many waiters it completed
     */
    fun onAck(connectionId: Int, ids: Collection<String>): Int = ids.count { id -> complete(connectionId, id, ControlResult.Acked) }

    /**
     * The mediator NACKed [ids] on the connection [connectionId] with [code].
     *
     * @return how many waiters it completed
     */
    fun onNack(connectionId: Int, ids: Collection<String>, code: NackCode, retryAfterSeconds: Long?): Int {
        val nacked = ControlResult.Nacked(code, retryAfterSeconds)
        return ids.count { id -> complete(connectionId, id, nacked) }
    }

    /**
     * The mediator answered [requestId] on the connection [connectionId] with a content reply of
     * [type] whose body is [body].
     *
     * @return how many waiters it completed: one or none
     */
    fun onReply(connectionId: Int, requestId: String, type: String, body: String): Int = if (complete(connectionId, requestId, ControlResult.Replied(type, body))) 1 else 0

    /**
     * The connection [connectionId] has ended: it is cleared when it is the one on record, and
     * every request written on it, or on an earlier connection, completes as
     * [ControlResult.ConnectionLost]. A later connection and its requests are left alone.
     */
    fun onConnectionEnded(connectionId: Int) {
        onConnectionDropped(connectionId)
        for ((id, waiter) in waiters) {
            if (waiter.connectionId <= connectionId && waiters.remove(id, waiter)) {
                waiter.answer.complete(ControlResult.ConnectionLost)
            }
        }
    }

    /**
     * The connection [connectionId] has ended, but answers it received may still be decoding: it is
     * cleared when it is the one on record, so no new request goes out on it, and its waiters are
     * left for those answers and for [onConnectionEnded].
     */
    fun onConnectionDropped(connectionId: Int) {
        _connection.update { current -> current?.takeUnless { it.id <= connectionId } }
    }

    /** Completes the waiter of [id] with [result] when it was registered on [connectionId]; true when it did. */
    private fun complete(connectionId: Int, id: String, result: ControlResult): Boolean {
        val waiter = waiters[id] ?: return false
        if (waiter.connectionId != connectionId || !waiters.remove(id, waiter)) return false
        return waiter.answer.complete(result)
    }
}

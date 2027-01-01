package com.nyx.nyxchat.data.websocket

import com.nyx.nyxchat.domain.websocket.model.MediatorNackedException
import com.nyx.nyxchat.domain.websocket.model.NackCode
import kotlinx.coroutines.CompletableDeferred
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Correlates outbound DIDComm messages with the mediator's ACK or NACK.
 *
 * The mediator (v1.1.11+) ACKs a client message with `body.ids` containing the `id` the client
 * put into its packed message, and a peer message's forward with the id of the forward
 * ([com.nyx.nyxchat.domain.model.RoutedFrame.ackId]). A waiter is therefore keyed by that outbound
 * message id, which removes the old "treat any inbound message whose type contains ack as *my*
 * ACK" guesswork. A NACK naming the id ends the waiter with the refusal.
 *
 * Registration has to happen before the message is written to the socket, otherwise a fast ACK
 * can arrive before there is anything to complete.
 */
@Singleton
class AckTracker @Inject constructor() {
    private val waiters = ConcurrentHashMap<String, CompletableDeferred<Unit>>()

    /** Number of outbound messages currently waiting for an ACK. Exposed for diagnostics/tests. */
    val pendingCount: Int
        get() = waiters.size

    /**
     * Registers a waiter for [messageId]. Must be called *before* the message is sent.
     * Calling twice for the same id returns the same waiter.
     */
    fun register(messageId: String): CompletableDeferred<Unit> = waiters.computeIfAbsent(messageId) { CompletableDeferred() }

    /** Drops the waiter for [messageId] without completing it. */
    fun unregister(messageId: String) {
        waiters.remove(messageId)
    }

    /**
     * Completes every waiter whose id appears in [ackedIds].
     *
     * @return how many outstanding waiters this ACK resolved.
     */
    fun onAckReceived(ackedIds: Collection<String>): Int {
        var matched = 0
        for (id in ackedIds) {
            val waiter = waiters.remove(id) ?: continue
            waiter.complete(Unit)
            matched++
        }
        return matched
    }

    /**
     * Fails every waiter whose id appears in [nackedIds] with a [MediatorNackedException] that
     * carries [code] and [retryAfterSeconds]: the mediator refused that message.
     *
     * @return how many outstanding waiters this NACK resolved.
     */
    fun onNackReceived(nackedIds: Collection<String>, code: NackCode, retryAfterSeconds: Long?, closed: Boolean = false): Int {
        var matched = 0
        for (id in nackedIds) {
            val waiter = waiters.remove(id) ?: continue
            waiter.completeExceptionally(MediatorNackedException(code, retryAfterSeconds, closed))
            matched++
        }
        return matched
    }

    /**
     * Fails every outstanding waiter — used when the socket drops so callers stop waiting
     * for an ACK that can no longer arrive. Uses [IOException] rather than a cancellation so
     * the failure is a value the caller maps, not a coroutine cancellation it must re-throw.
     */
    fun failAll(reason: String) {
        for (id in waiters.keys.toList()) {
            waiters.remove(id)?.completeExceptionally(IOException(reason))
        }
    }
}

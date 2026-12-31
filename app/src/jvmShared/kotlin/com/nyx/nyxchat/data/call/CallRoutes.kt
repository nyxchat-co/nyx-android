package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.domain.call.model.CallId
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Which device of the peer a call is settled with (protocol 10.4, "Several devices"). A call rings every device of the callee; the first
 * device that is heard from settles the call, and from then on signals go to that device only and a signal from another device of the
 * peer is not taken. A call we are called into is settled with the device that sent the offer.
 *
 * Memory only: a call that outlives the process is ended by its own timers.
 */
@Singleton
class CallRoutes @Inject constructor() {

    private val settled = object : LinkedHashMap<CallId, String>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<CallId, String>?) = size > CAPACITY
    }

    private val outgoing = object : LinkedHashMap<CallId, Unit>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<CallId, Unit>?) = size > CAPACITY
    }

    private class Offered(val callId: CallId, val connectionId: Int)

    /** The offers that asked for a ring dismiss, by the id of their relay. */
    private val offers = object : LinkedHashMap<String, Offered>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Offered>?) = size > CAPACITY
    }

    /** The call [callId] is one we placed. */
    @Synchronized
    fun placed(callId: CallId) {
        outgoing[callId] = Unit
    }

    @Synchronized
    fun isPlaced(callId: CallId): Boolean = callId in outgoing

    /** Settles [callId] with [via] unless another device settled it first; false when a signal from [via] is not to be taken. */
    @Synchronized
    fun settle(callId: CallId, via: String): Boolean = (settled.putIfAbsent(callId, via) ?: via) == via

    /** The device [callId] is settled with, or null while every device of the peer is still to be reached. */
    @Synchronized
    fun settledWith(callId: CallId): String? = settled[callId]

    /** The `call-relay` [requestId] of an offer of [callId] that asked for a dismiss goes out on the connection [connectionId]. */
    @Synchronized
    fun offerRelayed(requestId: String, callId: CallId, connectionId: Int) {
        offers[requestId] = Offered(callId, connectionId)
    }

    /** The call whose offer went out as [requestId] on [connectionId], once; null for any other. */
    @Synchronized
    fun dismissedOffer(requestId: String, connectionId: Int): CallId? {
        val offer = offers[requestId]?.takeIf { it.connectionId == connectionId } ?: return null
        offers.remove(requestId)
        return offer.callId
    }

    private companion object {
        const val CAPACITY = 32
    }
}

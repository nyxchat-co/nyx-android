package com.nyx.nyxchat.data.whistle

import com.nyx.nyxchat.domain.websocket.model.AckResult

/**
 * A scriptable [WhistleWire]: it records what is sent through it, wakes, holds, retirements and
 * delayed wakes, and answers each send with the next of [answers] (an [AckResult.Acked] when none
 * is left). [up] says whether the link is authenticated; [comesUpOnWake] lets a wake bring it up,
 * as a link that dials successfully does.
 */
class FakeWhistleWire : WhistleWire {
    data class Sent(val whistleDid: String, val to: String, val envelope: String, val openNavia: Boolean)

    var up = true
    var comesUpOnWake = false
    var accounts: Set<String> = emptySet()
    val answers = ArrayDeque<AckResult>()
    var onSend: (Sent) -> Unit = {}
    var failWith: Throwable? = null

    /** When set, a send suspends on it after it is recorded, as a send waiting for the mediator's answer does. */
    var hold: kotlinx.coroutines.CompletableDeferred<Unit>? = null

    /** Thrown by [carries], as a closed Navia does. */
    var carriesFailure: Throwable? = null

    val sent = mutableListOf<Sent>()
    val unconfirmed = mutableListOf<Sent>()
    val wakes = mutableListOf<String>()
    val held = mutableListOf<Pair<String, Long>>()
    val wakesAfter = mutableListOf<Pair<String, Long>>()
    val retired = mutableListOf<String>()

    override suspend fun carries(did: String): Boolean {
        carriesFailure?.let { throw it }
        return did in accounts
    }

    override fun isUp(whistleDid: String): Boolean = up

    override fun wake(whistleDid: String) {
        wakes += whistleDid
        if (comesUpOnWake) up = true
    }

    override suspend fun send(whistleDid: String, to: String, envelope: String, openNavia: Boolean, dial: Boolean): AckResult {
        failWith?.let { throw it }
        if (!up) return AckResult.NotConnected
        val frame = Sent(whistleDid, to, envelope, openNavia)
        sent += frame
        onSend(frame)
        hold?.await()
        return answers.removeFirstOrNull() ?: AckResult.Acked
    }

    override suspend fun sendUnconfirmed(whistleDid: String, to: String, envelope: String, openNavia: Boolean): Boolean {
        if (!up) return false
        unconfirmed += Sent(whistleDid, to, envelope, openNavia)
        return true
    }

    override fun holdFor(whistleDid: String, millis: Long) {
        held += whistleDid to millis
    }

    override fun wakeAfter(whistleDid: String, millis: Long) {
        wakesAfter += whistleDid to millis
    }

    override fun retire(whistleDid: String) {
        retired += whistleDid
    }
}

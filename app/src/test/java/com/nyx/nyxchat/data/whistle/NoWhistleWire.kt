package com.nyx.nyxchat.data.whistle

import com.nyx.nyxchat.domain.websocket.model.AckResult

/**
 * A [WhistleWire] for a test that has no whistle account: it carries none, and nothing is sent
 * through it.
 */
object NoWhistleWire : WhistleWire {
    override suspend fun carries(did: String): Boolean = false

    override fun isUp(whistleDid: String): Boolean = false

    override fun wake(whistleDid: String) = Unit

    override suspend fun send(whistleDid: String, to: String, envelope: String, openNavia: Boolean, dial: Boolean): AckResult = AckResult.NotConnected

    override suspend fun sendUnconfirmed(whistleDid: String, to: String, envelope: String, openNavia: Boolean): Boolean = false

    override fun holdFor(whistleDid: String, millis: Long) = Unit

    override fun wakeAfter(whistleDid: String, millis: Long) = Unit

    override fun retire(whistleDid: String) = Unit
}

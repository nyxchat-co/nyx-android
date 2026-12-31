package com.nyx.nyxchat.data.whistle

import com.nyx.nyxchat.domain.websocket.model.AckResult

/**
 * What the data layer sends from a whistle account: every frame of a whistle goes through here to
 * the account's link, never to the main socket ([com.nyx.nyxchat.domain.repository.WebSocketRepository]).
 * A caller that may send from any of our DIDs asks [carries] first.
 */
interface WhistleWire {
    /**
     * Whether [did] is a whistle account.
     *
     * @throws com.nyx.nyxchat.data.navia.NaviaClosedException when Navia is closed, as every
     *   background path meets it
     */
    suspend fun carries(did: String): Boolean

    /** Whether the link of [whistleDid] is authenticated now. */
    fun isUp(whistleDid: String): Boolean

    /** Asks the link of [whistleDid] to connect at once and to pick up what is owed. Returns at once. */
    fun wake(whistleDid: String)

    /**
     * Packs [envelope] from [whistleDid] to [to] and sends it on the account's link, waiting for the
     * mediator's answer. When the link is not authenticated nothing is packed (the ratchet does not
     * advance), the link is woken and the result is [AckResult.NotConnected].
     *
     * @param openNavia whether a closed Navia may be opened for the pack
     * @throws com.nyx.nyxchat.data.ratchet.RatchetNoSessionException when the pair has no session yet
     * @throws com.nyx.nyxchat.data.navia.NaviaClosedException when [openNavia] is false and Navia is closed
     * @param dial whether a link that is down may be woken; without it the answer is [AckResult.NotConnected] and nothing dials
     * @throws com.nyx.nyxchat.data.navia.ForeignMediatorException when the recipient names another mediator
     */
    suspend fun send(whistleDid: String, to: String, envelope: String, openNavia: Boolean, dial: Boolean = true): AckResult

    /**
     * [send] without the wait for an answer: true when the frame was written to the socket. When the
     * link is not authenticated nothing is packed and nothing is written, and the link is not woken:
     * the frame is dropped, so there is nothing owed for a dial to pick up.
     */
    suspend fun sendUnconfirmed(whistleDid: String, to: String, envelope: String, openNavia: Boolean): Boolean

    /** Keeps the link of [whistleDid] up for [millis] from now, waking it: the accept of a confirmed open. */
    fun holdFor(whistleDid: String, millis: Long)

    /**
     * After [millis], sends what [whistleDid] owes: at once when its link is up, else by waking the
     * link. The end of a `busy` answer's wait, or an open's gap.
     */
    fun wakeAfter(whistleDid: String, millis: Long)

    /**
     * The whistle is over (closed, deleted or its open expired): no new dial, and once the link has
     * written its last ACK its Tor port is given back and the link is forgotten.
     */
    fun retire(whistleDid: String)
}

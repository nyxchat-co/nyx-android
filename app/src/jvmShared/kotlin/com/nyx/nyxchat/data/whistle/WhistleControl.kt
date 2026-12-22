package com.nyx.nyxchat.data.whistle

import com.nyx.nyxchat.domain.websocket.model.ControlResult
import com.nyx.nyxchat.domain.websocket.model.MediatorFeature
import kotlinx.coroutines.flow.SharedFlow
import org.json.JSONObject

/**
 * The mediator's control plane on a whistle account's own link (`docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle",
 * "Control frames"): what the blob grants of a whistle thread (`docs/protocols/attachments.md`) are asked
 * through. A frame goes from the whistle DID to the mediator on the account's onion socket and
 * nowhere else, never on the main socket and never through [com.nyx.nyxchat.data.websocket.control.MediatorControlClient].
 */
interface WhistleControl {
    /**
     * Sends one control frame of [type] from [whistleDid], on that account's authenticated link, and
     * waits up to [timeoutMs] for its one answer. The frame needs a session that lists every
     * feature in [requires]; with no authenticated link, nothing is packed or written, the link is
     * woken and the answer is [ControlResult.NotSent] with `NOT_CONNECTED`. [members] are the body's
     * members other than `session`.
     */
    suspend fun request(whistleDid: String, type: String, requires: Set<MediatorFeature>, members: JSONObject, timeoutMs: Long): ControlReply

    /** The DID of each whistle account whose link has just authenticated, so work that waited for the link can start again. */
    val authentications: SharedFlow<String>
}

/**
 * What a control request came to, and the socket that answered it.
 *
 * @property connectionId the link's own count of the socket the request was written on, or the one
 *   that was up when nothing was written; 0 when there was none. Callers that judge a feature over
 *   two connections tell them apart by it.
 */
data class ControlReply(val result: ControlResult, val connectionId: Int)

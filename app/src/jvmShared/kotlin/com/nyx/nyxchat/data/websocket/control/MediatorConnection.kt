package com.nyx.nyxchat.data.websocket.control

import com.nyx.nyxchat.domain.websocket.model.MediatorFeature

/**
 * One authenticated connection to the mediator, as the control plane sees it.
 *
 * A connection without a session, or without a feature, is a fact about that connection only: the
 * next one can list more. Callers that judge a feature over several connections, such as
 * attachments' two-connection rule (`docs/protocols/attachments.md`, "Mediator control frames and transport"), tell connections apart by [id].
 *
 * @property id the connection generation of `WebSocketManager` that authenticated: every dial
 *   attempt gets a new one, so no two connections share it
 * @property session the session the AUTH ACK carried, or null when it carried none, as from a
 *   mediator before the mediator 1.2.8. Such a connection is sent no control frame.
 */
data class MediatorConnection(
    val id: Int,
    val session: MediatorSession?,
) {
    /** True when this connection's session lists [feature]; never without a session. */
    fun lists(feature: MediatorFeature): Boolean = session?.features?.contains(feature) == true
}

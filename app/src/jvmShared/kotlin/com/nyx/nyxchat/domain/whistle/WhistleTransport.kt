package com.nyx.nyxchat.domain.whistle

import com.nyx.nyxchat.domain.whistle.model.WhistleLinkState
import kotlinx.coroutines.flow.Flow

/**
 * What a screen needs of the whistle links: the state of a thread's link, keeping it open while the
 * thread is on screen, and getting Tor ready ahead of the first whistle.
 */
interface WhistleTransport {
    /** The state of the link of the whistle [conversationId]; [com.nyx.nyxchat.domain.whistle.model.WhistleLinkState.Idle] for a thread that has none. */
    fun state(conversationId: String): Flow<WhistleLinkState>

    /** Keeps the link of [conversationId] open, dialling at once, until [unpin]. Calls nest. */
    fun pin(conversationId: String)

    fun unpin(conversationId: String)

    /** Asks for Tor to start, for the Whistles directory and the new-whistle flow. A no-op without a baked onion host. */
    fun warmUp()
}

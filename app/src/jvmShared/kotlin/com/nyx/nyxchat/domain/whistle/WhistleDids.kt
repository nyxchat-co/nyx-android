package com.nyx.nyxchat.domain.whistle

/**
 * Which of our DIDs are whistle accounts (`docs/protocols/whistles.md`). Each thread has a DID and a link of its own at every
 * level, so no pass that covers several chats may write on, or dial, one of them ([MailboxHold]).
 */
interface WhistleDids {
    /** Whether [did] is one, or cannot be told from one: nothing is then sent for it beside other chats. */
    suspend fun isWhistleOrUnknown(did: String): Boolean

    /** Whether the link of [did] is authenticated. */
    fun isUp(did: String): Boolean
}

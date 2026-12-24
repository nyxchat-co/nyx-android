package com.nyx.nyxchat.domain.pay

/** A chat or a group as the catch-up of its marks sees it: our DID in it, and the DIDs this device has written to from that one. */
class ActiveChat(val own: String, val peers: List<String>) {
    override fun toString(): String = "ActiveChat(peers=${peers.size})"
}

/** The chats and groups that marks are kept on. */
fun interface ActiveChats {
    /**
     * Those with traffic since [millis], the most recent first, no blocked contact and no group that was left; and a code this
     * person scanned that may still be accepted, with no peer: the accept comes to [ActiveChat.own]. The peers are only those the mediator has already seen this device write to from [ActiveChat.own], so a
     * `fund` frame made of them tells it nothing new.
     */
    suspend fun since(millis: Long): List<ActiveChat>
}

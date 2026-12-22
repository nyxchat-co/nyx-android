package com.nyx.nyxchat.domain.rebind

/** A contact's move of a chat from one of its DIDs to another, `navia/1.0/did-rebind`. */
interface DidRebind {
    /**
     * Applies an unpacked `did-rebind` from a peer: the chat moves from the DID it came from to
     * the DID it names, on a fresh session started from the bundle it carries. A frame that fails
     * a check is dropped, with nothing written; one that was applied already changes nothing.
     */
    suspend fun applyReceived(messageJson: String)
}

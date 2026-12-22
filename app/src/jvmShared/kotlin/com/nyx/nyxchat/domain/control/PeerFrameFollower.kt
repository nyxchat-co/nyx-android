package com.nyx.nyxchat.domain.control

/**
 * What waits for a frame of ours to a DID to be taken by the mediator, so as never to leave alone:
 * a change of name or picture that would wake a locked phone for nothing.
 */
interface PeerFrameFollower {

    /**
     * A frame to [recipientDid] has just been taken by the mediator: what is owed that DID may go
     * right behind it. Returns at once.
     */
    fun releaseBehind(recipientDid: String)

    companion object {
        /** Holds nothing. */
        val None: PeerFrameFollower = object : PeerFrameFollower {
            override fun releaseBehind(recipientDid: String) = Unit
        }
    }
}

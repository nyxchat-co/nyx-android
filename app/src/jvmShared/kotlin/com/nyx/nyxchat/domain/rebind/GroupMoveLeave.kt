package com.nyx.nyxchat.domain.rebind

/** What a group that is moving onto a mailbox changes for the code that works on its roster, its leave and the frames addressed to us. */
interface GroupMoveLeave {
    /** Both DIDs of our own move of [groupId] while it is under way or was just made (the old one, the new one), else none. */
    suspend fun ownMoveEnds(groupId: String): List<String>

    /** Brings the new DID's link up before a leave from [groupId] picks the DIDs it goes from; does nothing for a group that is not moving. */
    suspend fun beforeLeave(groupId: String)

    /**
     * For each of [recipients], the DIDs of ours the leave to them is sent from. A group that is not moving sends every leave from
     * [ourDid] and answers an empty map. A group that is moving has two: a member who has a session on the new DID knows us only by it;
     * one who has none may not have applied the move, so they get the leave from the old DID too, and from the new one when their
     * session appears.
     */
    suspend fun leaveRoutes(groupId: String, ourDid: String, recipients: List<String>): Map<String, List<LeaveRoute>>

    companion object {
        val None = object : GroupMoveLeave {
            override suspend fun ownMoveEnds(groupId: String): List<String> = emptyList()

            override suspend fun beforeLeave(groupId: String) = Unit

            override suspend fun leaveRoutes(groupId: String, ourDid: String, recipients: List<String>): Map<String, List<LeaveRoute>> = emptyMap()
        }
    }
}

/** A DID a leave goes from, and how long after the leave it may be sent. */
data class LeaveRoute(val did: String, val delayMs: Long = 0)

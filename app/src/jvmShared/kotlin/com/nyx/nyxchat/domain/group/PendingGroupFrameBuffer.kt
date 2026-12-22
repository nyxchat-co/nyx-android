package com.nyx.nyxchat.domain.group

import org.json.JSONObject

/**
 * Where the chat and attachment handlers park a frame from a group member the roster does not
 * name yet, and where the roster handler has it handed back once it does.
 */
interface PendingGroupFrameBuffer {

    /**
     * Keeps [frame] when it is addressed to a group of ours, so the handler can return and the
     * frame be ACKed without the message being lost. Any other frame is dropped, as before.
     *
     * @return whether the frame is a new row; false when it was dropped, refused for its size, or
     *   already kept
     */
    suspend fun hold(frame: JSONObject, from: String, wireId: String): Boolean

    /**
     * Hands the kept frames of [groupId] whose sender is a member now back to the handlers, oldest
     * first. Throws once every frame was tried when a handler failed on one: that frame stays, and
     * the roster that asked for the release is run again.
     */
    suspend fun release(groupId: String)

    /** Drops the frames that waited longer than they may, in every group. */
    suspend fun pruneExpired()
}

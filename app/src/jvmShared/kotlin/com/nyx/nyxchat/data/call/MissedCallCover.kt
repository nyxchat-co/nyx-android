package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.domain.call.model.CallId

/**
 * Which calls the standing missed-call notification is for. It is withdrawn once every call it was posted for was handled on another
 * device of ours, and stays while it is also for a call that was never read. Memory only: of one that stood before this run of the
 * app nothing is known, so it stays.
 */
class MissedCallCover {
    private val calls = HashSet<CallId>()
    private var unnamed = false

    /** Whether a notification was posted that is not known to be gone. */
    val recorded: Boolean @Synchronized get() = unnamed || calls.isNotEmpty()

    /** A notification for [callId] is posted, null for a call never read; [standing] says that one is up already. */
    @Synchronized
    fun posted(callId: CallId?, standing: Boolean) {
        if (!standing) {
            cleared()
        } else if (calls.isEmpty()) {
            unnamed = true
        }
        if (callId == null) unnamed = true else calls.add(callId)
    }

    /** [callId] was handled elsewhere: true when the notification was for it and for no other call, and so goes. */
    @Synchronized
    fun handled(callId: CallId): Boolean = calls.remove(callId) && calls.isEmpty() && !unnamed

    @Synchronized
    fun cleared() {
        calls.clear()
        unnamed = false
    }
}

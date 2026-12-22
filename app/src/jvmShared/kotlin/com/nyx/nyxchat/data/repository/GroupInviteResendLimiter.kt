package com.nyx.nyxchat.data.repository

import java.util.concurrent.ConcurrentHashMap

/**
 * Lets one pending invite go out again at most once a minute per contact and group. The window
 * lives in memory only: a restart forgets it, which costs at most one extra resend.
 */
internal class GroupInviteResendLimiter {
    private val lastResend = ConcurrentHashMap<String, Long>()

    /** True and starts a new window when [now], a monotonic reading in ms, is at least [WINDOW_MS] past the last resend. */
    fun tryAcquire(groupId: String, contactPairwiseDid: String, now: Long): Boolean {
        var allowed = false
        lastResend.compute("$groupId|$contactPairwiseDid") { _, last ->
            allowed = last == null || now - last >= WINDOW_MS
            if (allowed) now else last
        }
        return allowed
    }

    /** Frees the window again when the resend never left the device. */
    fun release(groupId: String, contactPairwiseDid: String) {
        lastResend.remove("$groupId|$contactPairwiseDid")
    }

    companion object {
        const val WINDOW_MS = 60_000L
    }
}

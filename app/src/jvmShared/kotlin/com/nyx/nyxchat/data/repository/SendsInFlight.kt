package com.nyx.nyxchat.data.repository

import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Messages this process is actively sending right now, with the number of attempts holding each one.
 * The stale-send sweep and the expiry sweep both leave a row listed here to the attempt that works on it.
 *
 * A count rather than a set: an attempt that registers and then finds the row already claimed
 * backs out, and its exit leaves the registration of the attempt that is still sending intact.
 */
@Singleton
class SendsInFlight @Inject constructor() {
    private val held = ConcurrentHashMap<String, Int>()

    /** Registers one more attempt on [messageId] and returns how many hold it now, this one included. */
    fun enter(messageId: String): Int = held.merge(messageId, 1) { was, added -> was + added } ?: 1

    fun leave(messageId: String) {
        held.computeIfPresent(messageId) { _, was -> (was - 1).takeIf { it > 0 } }
    }

    fun holds(messageId: String): Boolean = held.containsKey(messageId)
}

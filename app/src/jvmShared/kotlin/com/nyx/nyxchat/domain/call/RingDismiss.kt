package com.nyx.nyxchat.domain.call

import kotlinx.coroutines.CompletableDeferred

/**
 * What a locked phone posts to dismiss a ring: the ring id and the dismiss secret of its wake (`docs/protocols/calls.md`,
 * "Ring dismiss"). Held in memory only, and never printed; whoever uses it up wipes it.
 */
class DismissToken(val bytes: ByteArray) {
    private val wiped = CompletableDeferred<Unit>()

    /** Suspends until [wipe], which follows the post. */
    suspend fun awaitWiped() = wiped.await()

    fun wipe() {
        bytes.fill(0)
        wiped.complete(Unit)
    }

    override fun toString(): String = "DismissToken"
}

/** Posts the [DismissToken] of a ring that was declined before its offer was read, and wipes it. Never throws but a cancellation. */
fun interface RingDismisser {
    suspend fun dismiss(token: DismissToken)

    companion object {
        /** For an install that is woken by no ring. */
        val None: RingDismisser = RingDismisser { it.wipe() }
    }
}

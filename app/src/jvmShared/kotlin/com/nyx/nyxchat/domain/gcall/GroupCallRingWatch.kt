package com.nyx.nyxchat.domain.gcall

import kotlinx.coroutines.delay
import kotlin.random.Random

/** The shortest wait between two peeks of a ringing call's room; each wait is drawn up to [RING_PEEK_MAX_MS], so members' peeks do not line up. */
const val RING_PEEK_MIN_MS = 4_000L

const val RING_PEEK_MAX_MS = 6_000L

/** A start this old or older is looked at once before it rings: its room may be empty already. */
const val LATE_START_MS = 10_000L

/** How long one look at a room may take: the request is cancelled then and the answer is unknown, so a late start rings. */
const val PEEK_BUDGET_MS = 3_000L

/**
 * What stops a ring (`docs/protocols/group-calls.md`, "Announcing"): the room of [call] is peeked 4 to 6 s after the ring began and then every
 * 4 to 6 s, and an answer of no one in it ends the ring, since the end of a call is quiet and there is no cancel push. An answer that is
 * unknown (offline, 404, refused, busy) leaves the ring on and waits at least as long as the server asked. The cap is the ring's own, which
 * is [GroupCallRules.RING_MAX_AGE_MS] after the start was received. Returns true when the room was found empty, false when the cap came
 * first or [ringing] says the person answered.
 */
suspend fun watchRing(
    call: GroupCall,
    peek: suspend (GroupCall) -> GroupCallPeek,
    now: () -> Long,
    ringing: () -> Boolean,
    period: () -> Long = { Random.nextLong(RING_PEEK_MIN_MS, RING_PEEK_MAX_MS + 1) },
): Boolean {
    var wait = period()
    while (now() + wait - call.receivedAtMs < GroupCallRules.RING_MAX_AGE_MS) {
        delay(wait)
        if (!ringing()) return false
        val answer = peek(call)
        if (answer.count == 0) return true
        wait = maxOf(period(), answer.retryAfterMs ?: 0L)
    }
    return false
}

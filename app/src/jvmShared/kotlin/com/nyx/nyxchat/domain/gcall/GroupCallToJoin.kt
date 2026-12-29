package com.nyx.nyxchat.domain.gcall

/** An empty room this soon after the start may only be a starter that has not connected yet: such an answer hides nothing. */
const val STRIP_GRACE_MS = 15_000L

/** How long a strip shows with no whole peek answer: since the start, or since the last answer that found someone in the room. */
const val STRIP_UNANSWERED_MS = 120_000L

/**
 * Whether a start of the group joins [call] instead, for a call the strip has not shown yet: with people in its room, while its
 * starter may still be connecting, with no answer while the strip would still show it, or with no answer within
 * [GroupCallSightings.LEFT_LIVE_MS] of our leaving it with others in it ([leftAt]). A definite empty answer ends that window.
 */
fun joinsInstead(call: GroupCall, answer: GroupCallPeek, nowMs: Long, leftAt: Long? = null): Boolean {
    if (leftAt != null && nowMs - leftAt < GroupCallSightings.LEFT_LIVE_MS && answer.count == null) return true
    val age = nowMs - call.receivedAtMs
    return when (val count = answer.count) {
        null -> age < STRIP_UNANSWERED_MS
        else -> count > 0 || age < STRIP_GRACE_MS
    }
}

/**
 * The open calls of a group a strip, the header or a tap may follow, lowest call id first (`docs/protocols/group-calls.md`, "The strip"):
 * live, with their secret, and not [hidden] by a strip in this run of the app. Every member sorts the same way, so all land in one room.
 */
fun openCalls(all: List<GroupCall>, hidden: Set<String>): List<GroupCall> = all.filter { it.status == GroupCallStatus.LIVE && it.secret != null && it.callId !in hidden }.sortedBy { it.callId }

/**
 * The first of [open] that is on by [joinsInstead] and what [peek] answers; null when none is. [now] is read before each peek, so one
 * that takes its whole budget does not age the call past a rule.
 */
suspend fun firstOnOf(open: List<GroupCall>, leftLiveAt: (String) -> Long?, now: () -> Long, peek: suspend (GroupCall) -> GroupCallPeek): GroupCall? = open.firstOrNull { call ->
    val at = now()
    joinsInstead(call, peek(call), at, leftLiveAt(call.callId))
}

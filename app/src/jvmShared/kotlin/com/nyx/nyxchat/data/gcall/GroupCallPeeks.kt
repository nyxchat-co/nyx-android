package com.nyx.nyxchat.data.gcall

import com.nyx.nyxchat.domain.call.CallConstants
import com.nyx.nyxchat.domain.gcall.GroupCall
import com.nyx.nyxchat.domain.gcall.GroupCallGatePort
import com.nyx.nyxchat.domain.gcall.GroupCallPeek
import com.nyx.nyxchat.utils.Base64Url
import kotlinx.coroutines.withTimeoutOrNull

/** How many are in [call]'s room now, on the route a join of it takes; a call whose secret is gone has an empty room. [patient] when nobody waits for the answer. */
internal suspend fun GroupCallGatePort.peek(call: GroupCall, patient: Boolean = false): GroupCallPeek {
    val secret = call.secret ?: return GroupCallPeek(0)
    return peek(GroupCallSecrets.room(secret), Base64Url.encode(GroupCallSecrets.joinToken(secret)), patient)
}

/** The same as [peek] for a decision that cannot wait: null when it does not come back within [CallConstants.QUEUED_OFFER_HOLD_MS], and a room the mediator does not hold is empty. */
internal suspend fun GroupCallGatePort.countSoon(call: GroupCall): Int? = holding(call) {
    withTimeoutOrNull(CallConstants.QUEUED_OFFER_HOLD_MS) { peek(call).let { if (it.notFound) 0 else it.count } }
}

/** One more party asks about [call]'s room: the strip, the ring watch, a tap or the call itself. */
internal fun GroupCallGatePort.hold(call: GroupCall) {
    call.secret?.let { hold(GroupCallSecrets.room(it)) }
}

/** A party that held [call]'s room stopped asking: the call ended, or its strip, ring or tap is done. */
internal fun GroupCallGatePort.release(call: GroupCall) {
    call.secret?.let { release(GroupCallSecrets.room(it)) }
}

/** [block] with [call]'s room held, given back after it, however it ends. */
internal suspend fun <T> GroupCallGatePort.holding(call: GroupCall, block: suspend () -> T): T {
    hold(call)
    return try {
        block()
    } finally {
        release(call)
    }
}

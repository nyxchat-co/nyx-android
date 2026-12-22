package com.nyx.nyxchat.ui.gcall

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** A group call the person asked to join, from the strip of a chat or from the ring; the call window joins it and clears the request. */
data class GroupCallJoin(val callId: String, val fromRing: Boolean)

object GroupCallJoins {
    private val pending = MutableStateFlow<GroupCallJoin?>(null)

    val requests: StateFlow<GroupCallJoin?> = pending

    fun request(callId: String, fromRing: Boolean) {
        pending.value = GroupCallJoin(callId, fromRing)
    }

    fun clear() {
        pending.value = null
    }
}

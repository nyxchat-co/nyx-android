package com.nyx.nyxchat.ui.gcall

import com.nyx.nyxchat.domain.gcall.GroupCallJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** The group call the person asked to join, from a chat or from the ring; the call window joins it and clears the request. */
object GroupCallJoins {
    private val pending = MutableStateFlow<GroupCallJoin?>(null)

    val requests: StateFlow<GroupCallJoin?> = pending

    fun request(join: GroupCallJoin) {
        pending.value = join
    }

    fun clear() {
        pending.value = null
    }
}

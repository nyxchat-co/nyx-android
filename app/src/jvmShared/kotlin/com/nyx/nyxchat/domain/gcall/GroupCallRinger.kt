package com.nyx.nyxchat.domain.gcall

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Rings the person for a group call that started, with Join and Decline. */
fun interface GroupCallRinger {
    /** The calls that ring now; a ring screen closes when its own is not among them. */
    val ringing: StateFlow<Set<String>> get() = MutableStateFlow(emptySet())

    fun ring(call: GroupCall)

    /** The ring of [callId] stops, joined or declined, and so does what [missed] left. */
    fun stop(callId: String) = Unit

    /** The person answered [callId] on the generic ring of its ring wake: it is joined, as from a ring. */
    fun answered(callId: String) = Unit

    /** The ring of [callId] stops and nobody answered it. */
    fun missed(callId: String) = stop(callId)
}

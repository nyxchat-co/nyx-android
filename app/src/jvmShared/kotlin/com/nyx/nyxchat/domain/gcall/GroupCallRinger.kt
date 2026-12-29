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

    /** The person answered [callId] on the generic ring of its ring wake, and [confirmed] the IP warning there: it is joined, as from a ring. */
    fun answered(callId: String, confirmed: Boolean) = Unit

    /** [callId] ended while it did not ring: what [answered] left for a person who is elsewhere goes. */
    fun ended(callId: String) = Unit

    /** The ring's own screen shows or is gone: while it shows, the ring sounds there and in no notification over it. */
    fun screenShows(callId: String, visible: Boolean) = Unit

    /** The ring of [callId] stops and nobody answered it. */
    fun missed(callId: String) = stop(callId)
}

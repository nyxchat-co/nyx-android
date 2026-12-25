package com.nyx.nyxchat.domain.gcall

/** Rings the person for a group call that started, with Join and Decline; no ring push, the start's own wake is enough. */
fun interface GroupCallRinger {
    fun ring(call: GroupCall)

    /** The ring of [callId] stops, joined or declined, and so does what [missed] left. */
    fun stop(callId: String) = Unit

    /** The ring of [callId] stops and nobody answered it. */
    fun missed(callId: String) = stop(callId)
}

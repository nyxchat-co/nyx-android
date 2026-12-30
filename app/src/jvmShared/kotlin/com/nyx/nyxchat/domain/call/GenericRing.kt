package com.nyx.nyxchat.domain.call

/** The ring a wake started before any offer was read, as a group call finds it. */
enum class GenericRing {
    /** Nothing that concerns the call: it was another group call's, and that one is over. */
    NONE,

    WAITING,

    /** Answered, and the app's PIN is asked for. */
    UNLOCKING,

    /** Answered, the app is open, and the person is asked whether the call may show the phone's IP address. */
    ASKED,

    /** Answered, and the app is open. */
    ANSWERED,

    /** Answered, and it ended before a call was found, a minute ago at most. */
    CONSENTED,

    /** It ran out or was cancelled while it waited, and what says so is the generic missed-call notification. */
    MISSED,

    /** The person declined it. */
    OVER,

    /** A 1:1 offer took it, or another group call that goes on. */
    TAKEN,

    ;

    val isUp: Boolean get() = this == WAITING || this == UNLOCKING || this == ASKED || this == ANSWERED

    val isAnswered: Boolean get() = this == UNLOCKING || this == ASKED || this == ANSWERED || this == CONSENTED
}

/** The part of the 1:1 call machine a group call's ring talks to. Times are on [CallClock]. */
interface GenericRingPort : CallEventSink {
    /** One generic ring, told apart from any that comes after it. */
    interface Ring {
        /** The person confirmed the IP warning for the answer to this ring. A lock takes that back. */
        val addressConfirmed: Boolean
    }

    /**
     * A `gcall-ring` that names the ring [ringId] was read, so its wake, if it is still on the way, rings no more. Returns the ring that
     * holds that id, which is that call's from now on: a 1:1 offer still takes it, and nothing else ends it but its own deadline, the
     * person and [CallEvent.GroupRingSettled]. Null when there is none, another group call has it, or an Answer was given on it to
     * callers that [ringId] is not one of: the ring then lets that id go.
     */
    suspend fun claim(ringId: Long): Ring?

    /** The ring that keeps a start from ringing at once: one that is up, or one that ended lately and no offer explained. */
    suspend fun besideStart(): Ring?

    /** How [ring] stands. Each look at a claimed ring keeps an answered one waiting for a while more. */
    suspend fun look(ring: Ring): GenericRing
}

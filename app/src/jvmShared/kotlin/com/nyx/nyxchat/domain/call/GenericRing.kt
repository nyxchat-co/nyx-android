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

    /** The person declined it, or it was let go at a time that fits the call but cannot be shown to be its own. */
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
     * A `gcall-ring` that reached the mediator at [queuedAtMs] was read, so its wake, if it is still on the way, rings no more. Returns
     * the ring its wake started or may have, which is that call's from now on: a 1:1 offer still takes it, and nothing else ends it but
     * its own deadline, the person and [CallEvent.GroupRingSettled]. Null when there is none, or another group call has it.
     */
    suspend fun claim(queuedAtMs: Long): Ring?

    /** The ring that keeps a start which reached the mediator at [queuedAtMs] from ringing at once: one that is up, or one that ended and no offer explained. */
    suspend fun besideStart(queuedAtMs: Long): Ring?

    /** How [ring] stands for a call that reached the mediator at [queuedAtMs]. Each look at a claimed ring keeps an answered one waiting for a while more. */
    suspend fun look(ring: Ring, queuedAtMs: Long): GenericRing
}

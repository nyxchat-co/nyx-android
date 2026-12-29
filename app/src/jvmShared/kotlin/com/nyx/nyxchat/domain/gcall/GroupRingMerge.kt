package com.nyx.nyxchat.domain.gcall

import com.nyx.nyxchat.domain.call.GenericRing

/**
 * One ring for one group call (`docs/protocols/group-calls.md`, "Ring wake"). Two things can ring for it: its start, read on an open
 * socket, and a ring wake, which the phone rings as a generic call before it can read whose it is. These are the decisions that keep
 * them apart, over facts read by [com.nyx.nyxchat.data.gcall.GroupRingTakeover].
 */
object GroupRingMerge {
    enum class StartStep {
        /** The start rings or notifies by its own rule. */
        ANNOUNCE,

        /** The start waits for its `gcall-ring`, which says whether the generic ring was this call's. */
        WAIT,

        /** The call's `gcall-ring` decides. */
        LEAVE,

        /** The person answered a ring that went before the start was read, so it rings however old it is. */
        RING_AFTER_ANSWER,

        /** The generic missed call was this one. */
        MISSED,

        /** The plain notification, with no ring. */
        NOTICE,
    }

    fun onStart(taken: Boolean, generic: GenericRing): StartStep = when {
        taken -> StartStep.LEAVE
        generic == GenericRing.NONE -> StartStep.ANNOUNCE
        else -> StartStep.WAIT
    }

    /**
     * The step of a start that waited for its `gcall-ring` in vain, beside a generic ring that now stands as [generic].
     *
     * @param ofLaterCall the call's `gcall-ring` was read, and showed that the call began after that ring
     * @param wakes a ring wake is sent for the chat, which is neither muted nor hidden and small enough
     */
    fun afterWait(generic: GenericRing, ofLaterCall: Boolean, wakes: Boolean): StartStep = when {
        generic == GenericRing.NONE -> StartStep.ANNOUNCE
        // Else the ring would run out as an ended call beside one that is on
        (generic == GenericRing.ANSWERED || generic == GenericRing.ASKED) && wakes && !ofLaterCall -> StartStep.RING_AFTER_ANSWER
        generic.isUp || generic == GenericRing.TAKEN || !wakes -> StartStep.NOTICE
        ofLaterCall -> StartStep.ANNOUNCE
        generic == GenericRing.CONSENTED -> StartStep.RING_AFTER_ANSWER
        generic == GenericRing.MISSED -> StartStep.MISSED
        else -> StartStep.NOTICE
    }

    /** What becomes of a generic ring that a `gcall-ring` claimed. */
    enum class Outcome {
        WAIT,
        JOIN,
        RING,

        /** The plain notification of the start, with no ring. */
        NOTICE,

        /** Nobody answered, and the group call says so in place of the generic notification. */
        MISSED,

        /** The answer is older than the ring: the room is looked at, and [onPeek] decides. */
        PEEK,

        /** Nothing more: the call is our own, was dealt with on this phone, or rings here by itself. */
        SILENT,

        /** The call is over, or never came. */
        OVER,
    }

    /**
     * What one look at a claimed ring finds.
     *
     * @property starter the root group DID of the call's starter, and [ringer] that of the ring's sender: a linked device starts and rings for its root
     * @property settled the call was joined or declined on this phone
     * @property rang the start rang here by itself, before the generic ring was claimed
     * @property busy a group call holds the phone
     * @property finishing a 1:1 call that is over still holds it, until its end went out
     * @property ending a member said that the call is over, and its room is being asked
     * @property askedMs how long the person has been asked about the phone's address
     * @property ageMs how long ago the call reached the mediator, by its ring
     * @property waitOver the start was waited for long enough
     */
    class Facts(
        val generic: GenericRing,
        val call: GroupCall?,
        val groupId: String,
        val starter: String?,
        val ringer: String,
        val settled: Boolean,
        val rang: Boolean,
        val busy: Boolean,
        val finishing: Boolean,
        val ending: Boolean,
        val askedMs: Long,
        val ageMs: Long,
        val waitOver: Boolean,
    )

    fun outcome(facts: Facts): Outcome = with(facts) {
        when {
            call?.ownStart == true || settled || generic == GenericRing.OVER || (rang && !generic.isAnswered) -> Outcome.SILENT
            generic == GenericRing.TAKEN -> Outcome.NOTICE
            generic == GenericRing.MISSED -> Outcome.MISSED
            // The PIN pad is in front; the join after it needs the open app
            generic == GenericRing.UNLOCKING -> Outcome.WAIT
            call == null -> if (waitOver) Outcome.OVER else Outcome.WAIT
            call.status != GroupCallStatus.LIVE || call.groupId != groupId || starter != ringer -> Outcome.OVER
            busy || (finishing && waitOver) -> Outcome.NOTICE
            // Nobody is there to answer, and the wait holds Tor and the call screen
            askedMs >= GroupCallRules.RING_MAX_AGE_MS -> Outcome.OVER
            finishing || (ending && !waitOver) || generic == GenericRing.ASKED -> Outcome.WAIT
            // However long the PIN took: age stops a ring, and there is none left to stop
            generic == GenericRing.ANSWERED -> Outcome.JOIN
            generic == GenericRing.CONSENTED -> Outcome.PEEK
            ageMs > GroupCallRules.RING_MAX_AGE_MS -> Outcome.NOTICE
            else -> Outcome.RING
        }
    }

    /** What becomes of an answer whose ring is gone, with [count] in the room, null when that did not come back: the microphone opens only for a call that is on. */
    fun onPeek(count: Int?, inForeground: Boolean): Outcome = when {
        count == 0 -> Outcome.NOTICE
        count == null || !inForeground -> Outcome.RING
        else -> Outcome.JOIN
    }
}

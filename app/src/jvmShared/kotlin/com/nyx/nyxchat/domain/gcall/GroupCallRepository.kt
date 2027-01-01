package com.nyx.nyxchat.domain.gcall

import com.nyx.nyxchat.domain.call.CallHandledHow
import com.nyx.nyxchat.domain.notification.model.NotificationKind
import kotlinx.coroutines.flow.Flow

/** The group calls this device knows of, behind the chat's call row and strip and the call runtime. */
interface GroupCallRepository {

    /**
     * Records the call of [start], spoken by [starterDid]. A call id seen before changes nothing.
     *
     * @return the call when it is new, null when it was known
     */
    suspend fun record(start: GroupCallStart, starterDid: String, receivedAtMs: Long, startedAtMs: Long, ownStart: Boolean): GroupCall?

    suspend fun get(callId: String): GroupCall?

    /**
     * Whether a call of [groupId] other than [callId] is open whose start reached this device at [sinceMs] or later, or so shortly
     * before that its rings may have left after ours ([GroupCallRules.RING_SPREAD_MAX_MS]): another member's or another device of ours.
     * An older one can stay open long after everyone left it, as nobody says the end of a call that failed.
     */
    suspend fun hasLaterLive(groupId: String, callId: String, sinceMs: Long): Boolean

    /** Every call of the group, oldest first. */
    fun observeFor(groupId: String): Flow<List<GroupCall>>

    /** Ends the call and blanks its secret. Ending twice changes nothing. */
    suspend fun end(callId: String, atMs: Long)

    suspend fun markJoined(callId: String, atMs: Long)

    /** Ends every call whose start reached this device before [beforeMs]: a room lives 12 hours. */
    suspend fun expire(beforeMs: Long, nowMs: Long)

    /**
     * Keeps the ring key [did] handed us in [groupId] unless one with an `n` as high is there, and forgets those of DIDs that left.
     * An `n` above [latest], the highest taken now, is kept as [latest], and of two such keys the later one to arrive stays. A key
     * kept with a higher `n` than that gives way.
     */
    suspend fun storeRingKey(groupId: String, did: String, key: GroupRingKey, latest: Long)

    /** The ring key of [did] in [groupId] while it is on the roster; null when it handed us none. */
    suspend fun ringKeyOf(groupId: String, did: String): ByteArray?
}

/** What the arrival of a call in a group chat does for the person: the ring, or the kind of notification the caller has to post instead (null when it rang or stays silent). */
fun interface GroupCallAnnouncer {
    suspend fun started(call: GroupCall): NotificationKind?

    /** The starter rang this device for its call: a ring that a push already started is that call's from now on. */
    fun rang(ring: GroupRingFrame) = Unit

    /** The person joined [callId]: its ring stops on this device and leaves nothing behind. */
    fun stopRing(callId: String) = Unit

    /** The person declined [callId]: its ring goes quiet on this device and leaves nothing behind. */
    fun declineRing(callId: String) = stopRing(callId)

    /** The person tapped Answer on the ring of [callId]: what another device of ours does with the call no longer ends it here. */
    fun answering(callId: String) = Unit

    /** The Answer to [callId] was taken back before the call was joined: a word of another device that came meanwhile holds now. */
    fun answerGivenUp(callId: String) = Unit

    /** Another device of ours did [how] with [callId] of [groupId]: nothing of it rings or is noticed here, unless it was answered here. */
    fun handledElsewhere(callId: String, groupId: String, how: CallHandledHow) = Unit

    /** [callId] is over: a ring of it that nobody answered stops as a missed call. */
    fun callEnded(callId: String) = Unit

    /** Another ring was answered: the group calls that still ring end as missed calls. */
    fun missRinging() = Unit
}

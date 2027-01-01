package com.nyx.nyxchat.data.gcall

import com.nyx.nyxchat.data.call.CallDevices
import com.nyx.nyxchat.data.call.CallEngagement
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.auth.isLockRefusal
import com.nyx.nyxchat.domain.call.CallClock
import com.nyx.nyxchat.domain.call.CallConstants
import com.nyx.nyxchat.domain.call.CallEnvironment
import com.nyx.nyxchat.domain.call.CallEvent
import com.nyx.nyxchat.domain.call.CallFreshness
import com.nyx.nyxchat.domain.call.CallHandledHow
import com.nyx.nyxchat.domain.call.CallHandledSync
import com.nyx.nyxchat.domain.call.GenericRing
import com.nyx.nyxchat.domain.call.GenericRingPort
import com.nyx.nyxchat.domain.gcall.GroupCall
import com.nyx.nyxchat.domain.gcall.GroupCallEndCheck
import com.nyx.nyxchat.domain.gcall.GroupCallGatePort
import com.nyx.nyxchat.domain.gcall.GroupCallRepository
import com.nyx.nyxchat.domain.gcall.GroupCallRinger
import com.nyx.nyxchat.domain.gcall.GroupCallRules
import com.nyx.nyxchat.domain.gcall.GroupCallStatus
import com.nyx.nyxchat.domain.gcall.GroupRingFrame
import com.nyx.nyxchat.domain.gcall.GroupRingMerge
import com.nyx.nyxchat.domain.gcall.GroupRingMerge.Outcome
import com.nyx.nyxchat.domain.gcall.GroupRingMerge.StartStep
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.storage.StorageClock
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

/** Announces a start by its own rule, with a ring only where [mayRing]. */
typealias ShowStart = suspend (call: GroupCall, mayRing: Boolean) -> Unit

/**
 * Has a group call ring once, whether its start or a ring wake came first (`docs/protocols/group-calls.md`, "Ring wake"). A `gcall-ring`
 * claims the generic ring that its wake started, waits for the call's start ([startWaitOver]) and carries out what
 * [GroupRingMerge] makes of the two; a start beside a generic ring waits for its `gcall-ring`. Nothing here holds up the lane it came on.
 *
 * The age of a call that has a `gcall-ring` is its `age_ms` and the time since on [CallClock], whatever the phone's own clock says.
 */
@Singleton
class GroupRingTakeover @Inject constructor(
    private val generic: dagger.Lazy<GenericRingPort>,
    private val environment: CallEnvironment,
    private val calls: GroupCallRepository,
    private val conversations: dagger.Lazy<ConversationDao>,
    private val members: dagger.Lazy<GroupMemberDao>,
    private val devices: dagger.Lazy<CallDevices>,
    private val gate: GroupCallGatePort,
    private val endCheck: GroupCallEndCheck,
    private val ringer: GroupCallRinger,
    private val engagement: CallEngagement,
    private val mediator: dagger.Lazy<WebSocketRepository>,
    @ApplicationScope private val scope: CoroutineScope,
    private val monotonic: CallClock,
    private val wallClock: StorageClock,
    private val handled: dagger.Lazy<CallHandledSync> = dagger.Lazy { CallHandledSync.None },
) {
    /** What became of a call's `gcall-ring`. */
    private enum class RingFrame {
        /** None was read. */
        UNREAD,

        /** Read, and no ring is its own: one is being asked for, or the one it claimed gave the start back to its own rule. */
        READ,

        /** No generic ring had its id. */
        NO_GENERIC_RING,

        /** It claimed a generic ring, and decides what the person sees, for good. */
        DECIDING,

        /** As [DECIDING], with the start still to come when it was decided that it does not ring. */
        UNRUNG,

        ;

        val decides: Boolean get() = this == DECIDING || this == UNRUNG
    }

    /**
     * What this phone knows of one group call's ring: [rang] from its start, [settled] by a Join or a Decline here, [answering] since
     * Answer is on here, [elsewhere] the word of another device of ours once it holds here, [kept] that word while the Answer is on.
     */
    private data class RingClaim(
        val frame: RingFrame = RingFrame.UNREAD,
        val rang: Boolean = false,
        val settled: Boolean = false,
        val answering: Boolean = false,
        val elsewhere: Word? = null,
        val kept: Word? = null,
    )

    /** What another device of ours did with a call, and the group it named for it. */
    data class Word(val groupId: String, val how: CallHandledHow)

    /** By call id, the one written to last at the end. */
    private val claims = LinkedHashMap<String, RingClaim>()

    /** The starts that wait for their `gcall-ring`. */
    private val waits = SupervisorJob(scope.coroutineContext[Job])

    /** Whether the start of [call] is announced later, by [show], or not at all, because a ring wake rang for it or may have. */
    suspend fun holds(call: GroupCall, show: ShowStart): Boolean {
        if (claimOf(call.callId).frame == RingFrame.UNRUNG) {
            show(call, false)
            return true
        }
        // Read before the claim: a ring that is claimed in between has its call there already
        val ring = generic.get().besideStart()
        return when (GroupRingMerge.onStart(claimOf(call.callId).frame.decides, ring?.let { generic.get().look(it) } ?: GenericRing.NONE)) {
            StartStep.ANNOUNCE -> false
            StartStep.WAIT -> {
                if (ring != null) launchGuarded(waits) { awaitRingOf(call, ring, show) }
                true
            }
            else -> true
        }
    }

    private suspend fun awaitRingOf(call: GroupCall, ring: GenericRingPort.Ring, show: ShowStart) {
        var seen = generic.get().look(ring)
        var waited = 0L
        while (seen.isUp && waited < START_WAIT_MS) {
            delay(POLL_MS)
            waited += POLL_MS
            seen = generic.get().look(ring)
        }
        // The call's own frame comes right behind the start, if it still comes
        if (!seen.isUp && claimOf(call.callId).frame != RingFrame.NO_GENERIC_RING) delay(RING_BEHIND_START_MS)
        if (claimOf(call.callId).frame.decides) return
        val live = calls.get(call.callId)?.status == GroupCallStatus.LIVE
        seen = generic.get().look(ring)
        when (GroupRingMerge.afterWait(seen, claimOf(call.callId).frame == RingFrame.NO_GENERIC_RING, wakes(call.groupId)).takeIf { live }) {
            StartStep.ANNOUNCE -> show(call, true)
            // As old as makes the announcer look into the room first
            StartStep.RING_AFTER_ANSWER -> {
                answering(call.callId)
                show(call.aged(GroupCallRules.PEEK_MIN_AGE_MS), settle(ring, seen, over = false))
            }
            else -> show(call, false)
        }
    }

    /** Whether a ring wake is sent for the group, by what its DID was last advertised with. */
    private suspend fun wakes(groupId: String): Boolean {
        val chat = conversations.get().getConversationById(groupId)?.let { ConversationMapper.toDomainModel(it) } ?: return false
        return GroupCallRules.rings(chat.mutedUntil, chat.isHidden, members.get().getMemberCount(groupId), wallClock.nowMillis())
    }

    /** Whether [call] may ring from its start now: not beside a generic ring. */
    suspend fun mayRing(call: GroupCall): Boolean {
        // Noted before the look, so that a `gcall-ring` which claims a ring in between finds this one
        if (note(call.callId) { it.copy(rang = true) }.elsewhere?.groupId == call.groupId) return false
        if (generic.get().besideStart()?.let { generic.get().look(it).isUp } != true) return true
        note(call.callId) { it.copy(rang = false) }
        return false
    }

    /** The person joined or declined [callId] here. */
    fun settled(callId: String) {
        note(callId) { it.copy(settled = true) }
    }

    /** The person declined [callId] on the ring of its start here, which their other devices are told. */
    fun declined(callId: String) {
        settled(callId)
        launchGuarded {
            val call = calls.get(callId) ?: return@launchGuarded
            handled.get().group(call.groupId, callId, CallHandledHow.DECLINED, wallClock.nowMillis() - call.startedAtMs)
        }
    }

    /** The person answered [callId] here: it goes on whatever another device of ours does with it, unless the Answer is taken back. */
    fun answering(callId: String) {
        note(callId) { it.copy(answering = true, elsewhere = null, kept = it.kept ?: it.elsewhere) }
    }

    /** The Answer given to [callId] here was taken back. Returns the word that came meanwhile, which holds from now on. */
    fun answerGivenUp(callId: String): Word? {
        val before = note(callId) { it.copy(answering = false, elsewhere = it.elsewhere ?: it.kept?.takeUnless { _ -> it.settled }, kept = null) }
        return before.kept.takeUnless { before.settled }
    }

    /** Another device of ours answered or declined [callId]. False when it was dealt with on this one, or is answered here, where it goes on. */
    fun handledElsewhere(callId: String, word: Word): Boolean {
        val before = note(callId) {
            when {
                it.settled -> it
                it.answering -> it.copy(kept = word)
                else -> it.copy(elsewhere = word)
            }
        }
        return !before.settled && !before.answering
    }

    fun isHandledElsewhere(call: GroupCall): Boolean = claimOf(call.callId).elsewhere?.groupId == call.groupId

    /** A `gcall-ring` was read off the call lane. */
    fun received(ring: GroupRingFrame, show: ShowStart) {
        // Without an id nothing ties the frame to a wake, and a claim is all it is for
        val ringId = ring.ringId ?: return
        val queuedAt = CallFreshness.queuedAt(monotonic.elapsedRealtimeMs(), ring.ageMs)
        launchGuarded {
            // A ring goes to the DID whose key rang: on a linked device its own, not the root the group names
            val ours = members.get().getOurGroupDid(ring.groupId)?.let { devices.get().ownDevice(it) } == ring.to && wakes(ring.groupId)
            if (!ours || note(ring.callId) { if (it.frame == RingFrame.UNREAD) it.copy(frame = RingFrame.READ) else it }.frame != RingFrame.UNREAD) {
                generic.get().handle(CallEvent.RingRead(ringId))
                return@launchGuarded
            }
            val claimed = generic.get().claim(ringId)
            note(ring.callId) { it.copy(frame = if (claimed == null) RingFrame.NO_GENERIC_RING else RingFrame.DECIDING) }
            if (claimed != null) decide(ring, claimed, queuedAt, show)
        }
    }

    /** Follows a claimed ring to its end, through an app lock too, where nothing can be read: the ring still waits for its answer. */
    private suspend fun decide(ring: GroupRingFrame, claimed: GenericRingPort.Ring, queuedAt: Long, show: ShowStart) {
        var waited = 0L
        var askedAt: Long? = null
        var answeredHere = false
        while (true) {
            val seen = generic.get().look(claimed)
            // An Answer given here stands against the word of another device until it is taken back
            if (seen.isAnswered) {
                answeredHere = true
                answering(ring.callId)
            } else if (answeredHere && seen == GenericRing.WAITING) {
                answeredHere = false
                answerGivenUp(ring.callId)
            }
            val now = monotonic.elapsedRealtimeMs()
            askedAt = if (seen == GenericRing.ASKED) askedAt ?: now else null
            // Null while nothing can be read: the keys are closed, or a lock has closed the database ahead of them
            val facts = if (environment.keysOpen()) factsOf(ring, queuedAt, seen, askedMs = askedAt?.let { now - it } ?: 0, waitOver = startWaitOver(waited, now - queuedAt, seen)) else null
            val call = facts?.call
            var outcome = when {
                facts != null -> GroupRingMerge.outcome(facts)
                seen.isUp || seen == GenericRing.CONSENTED -> Outcome.WAIT
                seen == GenericRing.MISSED && !claimOf(ring.callId).let { it.rang || it.elsewhere?.groupId == ring.groupId } -> Outcome.MISSED
                else -> return
            }
            if (outcome == Outcome.WAIT) {
                delay(POLL_MS)
                // The next session has a connection and a queue of its own
                waited = if (facts != null) waited + POLL_MS else 0
                continue
            }
            // Declined on the generic ring, before whose call it was could be read: told now that it is
            if (seen == GenericRing.OVER && facts != null) {
                settled(ring.callId)
                launchGuarded { handled.get().group(ring.groupId, ring.callId, CallHandledHow.DECLINED, now - queuedAt) }
            }
            if (outcome == Outcome.PEEK && call != null) outcome = GroupRingMerge.onPeek(gate.countSoon(call), environment.inForeground())
            // Refused when the person answered or declined meanwhile or an offer took the ring, which changes the outcome
            if (seen != GenericRing.TAKEN && seen != GenericRing.OVER && !settle(claimed, seen, over = outcome == Outcome.OVER, endSeen = call != null && call.status != GroupCallStatus.LIVE, joins = ring.callId.takeIf { outcome == Outcome.JOIN })) {
                delay(POLL_MS)
                continue
            }
            Logger.i(TAG, "Group ring taken over: $outcome")
            when (outcome) {
                Outcome.JOIN -> {
                    settled(ring.callId)
                    // An answer whose ring went before the call was found is asked again
                    ringer.answered(ring.callId, confirmed = seen == GenericRing.ANSWERED && claimed.addressConfirmed)
                }
                Outcome.RING -> call?.let { show(it.aged(if (seen.isUp) monotonic.elapsedRealtimeMs() - queuedAt else GroupCallRules.PEEK_MIN_AGE_MS), true) }
                Outcome.NOTICE -> showWithoutRing(ring.callId, show)
                Outcome.MISSED -> ringer.missed(ring.callId)
                Outcome.OVER -> when {
                    seen == GenericRing.WAITING -> ringer.missed(ring.callId)
                    // The window of the answered ring said that the call ended, so a start that still comes has its own rule
                    call == null -> note(ring.callId) { it.copy(frame = RingFrame.READ) }
                }
                else -> Unit
            }
            return
        }
    }

    /**
     * The start is the newest message of the queue and the ring overtakes all of it, so the wait counts from where the queue went quiet.
     * A queue that never does ends it when a ring would end: 45 s from its sending, or from the takeover once the person answered.
     */
    private fun startWaitOver(waited: Long, ageMs: Long, seen: GenericRing): Boolean = (if (seen.isAnswered) waited else ageMs) >= GroupCallRules.RING_MAX_AGE_MS || minOf(waited, mediator.get().queueQuietMs()) >= START_WAIT_MS

    @Synchronized
    private fun claimOf(callId: String): RingClaim = claims[callId] ?: RingClaim()

    /**
     * Changes the claim of [callId] and returns the one it replaced. Only the calls written to last are kept: of one that many calls
     * came after, no start, ring or answer is still to come.
     */
    @Synchronized
    private fun note(callId: String, change: (RingClaim) -> RingClaim): RingClaim {
        val before = claims.remove(callId) ?: RingClaim()
        claims[callId] = change(before)
        if (claims.size > KEPT_CLAIMS) claims.remove(claims.keys.first())
        return before
    }

    private suspend fun settle(ring: GenericRingPort.Ring, seen: GenericRing, over: Boolean, endSeen: Boolean = true, joins: String? = null): Boolean = generic.get().handle(CallEvent.GroupRingSettled(ring, seen, over, endSeen, joins))

    /** Announces the start without a ring, here when it was read and by itself when it is still to come. */
    private suspend fun showWithoutRing(callId: String, show: ShowStart) {
        val call = calls.get(callId) ?: run {
            note(callId) { it.copy(frame = RingFrame.UNRUNG) }
            // Recorded in between, it found the call taken alone
            calls.get(callId)
        }
        call?.let { show(it, false) }
    }

    /** What the rules of a claimed ring read, null when the lock refuses the read. */
    private suspend fun factsOf(ring: GroupRingFrame, queuedAt: Long, seen: GenericRing, askedMs: Long, waitOver: Boolean): GroupRingMerge.Facts? = try {
        val call = calls.get(ring.callId)
        GroupRingMerge.Facts(
            generic = seen,
            call = call,
            groupId = ring.groupId,
            starter = call?.let { devices.get().rootOf(it.starterDid) },
            ringer = devices.get().rootOf(ring.from),
            settled = claimOf(ring.callId).settled || call?.joinedAtMs != null,
            elsewhere = claimOf(ring.callId).elsewhere?.groupId == ring.groupId,
            rang = claimOf(ring.callId).rang,
            busy = engagement.groupEngaged,
            finishing = engagement.oneToOneEngaged,
            ending = endCheck.isUndecided(ring.callId),
            askedMs = askedMs,
            ageMs = monotonic.elapsedRealtimeMs() - queuedAt,
            waitOver = waitOver,
        )
    } catch (e: Exception) {
        if (e.isLockRefusal()) null else throw e
    }

    /** This call as one that began [ageMs] ago by the phone's own clock, which every rule of a ring reads. */
    private fun GroupCall.aged(ageMs: Long): GroupCall {
        val began = wallClock.nowMillis() - ageMs
        return GroupCall(callId, groupId, starterDid, media, status, secret, began, began, endedAtMs, ownStart, joinedAtMs)
    }

    /** A lock ends the wait of the starts, which can neither ring nor be read in a closed session. */
    fun onLocked() = waits.cancelChildren()

    private fun launchGuarded(context: CoroutineContext = EmptyCoroutineContext, block: suspend () -> Unit) {
        scope.launch(context) {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "Group ring not settled: ${e.javaClass.simpleName}")
            }
        }
    }

    private companion object {
        const val TAG = "GroupRing"
        const val START_WAIT_MS = 10_000L
        const val RING_BEHIND_START_MS = 1_500L

        const val KEPT_CLAIMS = 64

        /** Each look renews the claim's hold, so many fit in one, the reads between two looks included. */
        const val POLL_MS = CallConstants.CLAIM_HOLD_MS / 8
    }
}

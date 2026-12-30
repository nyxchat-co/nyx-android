package com.nyx.nyxchat.data.gcall

import com.nyx.nyxchat.data.call.CallDevices
import com.nyx.nyxchat.data.call.CallEngagement
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.call.CallClock
import com.nyx.nyxchat.domain.call.CallConstants
import com.nyx.nyxchat.domain.call.CallEnvironment
import com.nyx.nyxchat.domain.call.CallEvent
import com.nyx.nyxchat.domain.call.CallFreshness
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
import java.util.concurrent.ConcurrentHashMap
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
) {
    /** The calls whose `gcall-ring` decides what the person sees, for good. */
    private val taken = ConcurrentHashMap.newKeySet<String>()

    /** Of [taken], those whose start was still to come when it was decided that it does not ring. */
    private val unrung = ConcurrentHashMap.newKeySet<String>()

    /** The calls whose `gcall-ring` was read: one that is delivered again asks for no other ring. */
    private val claims = ConcurrentHashMap.newKeySet<String>()

    /** The calls whose `gcall-ring` found no generic ring that could be theirs. */
    private val ofLaterCalls = ConcurrentHashMap.newKeySet<String>()

    /** The calls that rang here from their start. */
    private val rang = ConcurrentHashMap.newKeySet<String>()

    /** The calls that were joined or declined here. */
    private val settled = ConcurrentHashMap.newKeySet<String>()

    /** The starts that wait for their `gcall-ring`. */
    private val waits = SupervisorJob(scope.coroutineContext[Job])

    /** Whether the start of [call] is announced later, by [show], or not at all, because a ring wake rang for it or may have. */
    suspend fun holds(call: GroupCall, show: ShowStart): Boolean {
        if (call.callId in unrung) {
            show(call, false)
            return true
        }
        val queuedAt = CallFreshness.queuedAt(monotonic.elapsedRealtimeMs(), wallClock.nowMillis() - call.receivedAtMs)
        // Read before [taken]: a ring that is claimed in between has its call there already
        val ring = generic.get().besideStart(queuedAt)
        return when (GroupRingMerge.onStart(call.callId in taken, ring?.let { generic.get().look(it, queuedAt) } ?: GenericRing.NONE)) {
            StartStep.ANNOUNCE -> false
            StartStep.WAIT -> {
                if (ring != null) launchGuarded(waits) { awaitRingOf(call, queuedAt, ring, show) }
                true
            }
            else -> true
        }
    }

    private suspend fun awaitRingOf(call: GroupCall, queuedAt: Long, ring: GenericRingPort.Ring, show: ShowStart) {
        var seen = generic.get().look(ring, queuedAt)
        var waited = 0L
        while (seen.isUp && waited < START_WAIT_MS) {
            delay(POLL_MS)
            waited += POLL_MS
            seen = generic.get().look(ring, queuedAt)
        }
        // The call's own frame comes right behind the start, if it still comes
        if (!seen.isUp && call.callId !in ofLaterCalls) delay(RING_BEHIND_START_MS)
        if (call.callId in taken) return
        val live = calls.get(call.callId)?.status == GroupCallStatus.LIVE
        seen = generic.get().look(ring, queuedAt)
        when (GroupRingMerge.afterWait(seen, call.callId in ofLaterCalls, wakes(call.groupId)).takeIf { live || it == StartStep.MISSED }) {
            StartStep.ANNOUNCE -> show(call, true)
            // As old as makes the announcer look into the room first
            StartStep.RING_AFTER_ANSWER -> show(call.aged(GroupCallRules.PEEK_MIN_AGE_MS), settle(ring, seen, over = false))
            StartStep.MISSED -> if (settle(ring, seen, over = false)) ringer.missed(call.callId)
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
        val now = monotonic.elapsedRealtimeMs()
        // Noted before the look, so that a `gcall-ring` which claims a ring in between finds this one
        rang += call.callId
        if (generic.get().besideStart(now)?.let { generic.get().look(it, now).isUp } != true) return true
        rang -= call.callId
        return false
    }

    /** The person joined or declined [callId] here. */
    fun settled(callId: String) {
        settled += callId
    }

    /** A `gcall-ring` was read off the call lane. */
    fun received(ring: GroupRingFrame, show: ShowStart) {
        val queuedAt = CallFreshness.queuedAt(monotonic.elapsedRealtimeMs(), ring.ageMs)
        launchGuarded {
            if (members.get().getOurGroupDid(ring.groupId) != ring.to || !wakes(ring.groupId) || !claims.add(ring.callId)) return@launchGuarded
            val claimed = generic.get().claim(queuedAt)
            if (claimed == null) {
                ofLaterCalls += ring.callId
            } else {
                taken += ring.callId
                decide(ring, claimed, queuedAt, show)
            }
        }
    }

    /** Follows a claimed ring to its end, through an app lock too, where nothing can be read: the ring still waits for its answer. */
    private suspend fun decide(ring: GroupRingFrame, claimed: GenericRingPort.Ring, queuedAt: Long, show: ShowStart) {
        var waited = 0L
        var askedAt: Long? = null
        while (true) {
            val seen = generic.get().look(claimed, queuedAt)
            val now = monotonic.elapsedRealtimeMs()
            askedAt = if (seen == GenericRing.ASKED) askedAt ?: now else null
            val open = environment.keysOpen()
            val call = if (open) calls.get(ring.callId) else null
            var outcome = when {
                open -> GroupRingMerge.outcome(factsOf(ring, call, queuedAt, seen, askedMs = askedAt?.let { now - it } ?: 0, waitOver = startWaitOver(waited, now - queuedAt, seen)))
                seen.isUp || seen == GenericRing.CONSENTED -> Outcome.WAIT
                seen == GenericRing.MISSED && ring.callId !in rang -> Outcome.MISSED
                else -> return
            }
            if (outcome == Outcome.WAIT) {
                delay(POLL_MS)
                // The next session has a connection and a queue of its own
                waited = if (open) waited + POLL_MS else 0
                continue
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
                    call == null -> taken -= ring.callId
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

    private suspend fun settle(ring: GenericRingPort.Ring, seen: GenericRing, over: Boolean, endSeen: Boolean = true, joins: String? = null): Boolean = generic.get().handle(CallEvent.GroupRingSettled(ring, seen, over, endSeen, joins))

    /** Announces the start without a ring, here when it was read and by itself when it is still to come. */
    private suspend fun showWithoutRing(callId: String, show: ShowStart) {
        val call = calls.get(callId) ?: run {
            unrung += callId
            // Recorded in between, it found the call taken alone
            calls.get(callId)
        }
        call?.let { show(it, false) }
    }

    private suspend fun factsOf(ring: GroupRingFrame, call: GroupCall?, queuedAt: Long, seen: GenericRing, askedMs: Long, waitOver: Boolean) = GroupRingMerge.Facts(
        generic = seen,
        call = call,
        groupId = ring.groupId,
        starter = call?.let { devices.get().rootOf(it.starterDid) },
        ringer = devices.get().rootOf(ring.from),
        settled = ring.callId in settled || call?.joinedAtMs != null,
        rang = ring.callId in rang,
        busy = engagement.groupEngaged,
        finishing = engagement.oneToOneEngaged,
        ending = endCheck.isUndecided(ring.callId),
        askedMs = askedMs,
        ageMs = monotonic.elapsedRealtimeMs() - queuedAt,
        waitOver = waitOver,
    )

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

        /** Each look renews the claim's hold, so many fit in one, the reads between two looks included. */
        const val POLL_MS = CallConstants.CLAIM_HOLD_MS / 8
    }
}

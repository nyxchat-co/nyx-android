package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.domain.call.CallEffect
import com.nyx.nyxchat.domain.call.model.CallFailure
import com.nyx.nyxchat.domain.call.model.CallId
import com.nyx.nyxchat.domain.call.model.CallSignal
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Sends the call signals one at a time, and a hang-up on a lane of its own (`docs/protocols/calls.md`, "On the device").
 *
 * An `end` never overtakes a signal of its own call: the mediator refuses a non-ring relay before the callee has taken the ring,
 * so an `end` ahead of its offer is lost and the offer then rings. The send of that call still going out is cancelled and
 * awaited first, which cuts a dial, a funding or a backoff at once; a frame it already wrote stays ahead of the `end` on the
 * same socket. What is still queued for the call is never sent.
 *
 * The answer to a ring is not cut at once: its `end` goes only behind an answer the relay took, so that a caller whose
 * answer never got there is told nothing. The `end` waits [ANSWER_WAIT_MS] for it at most, beside the lane.
 *
 * Every submitted signal is reported exactly once: with its outcome, or as failed when it was cancelled or skipped.
 */
class CallSendLanes(
    scope: CoroutineScope,
    private val send: suspend (CallEffect.SendSignal) -> RelayOutcome,
    private val report: suspend (CallEffect.SendSignal, RelayOutcome) -> Unit,
) {
    private val endEffects = Channel<CallEffect.SendSignal>(Channel.UNLIMITED)
    private val otherEffects = Channel<CallEffect.SendSignal>(Channel.UNLIMITED)

    private val lock = Any()
    private val endedCalls = LinkedHashSet<CallId>()

    /** Calls whose answer to the ring the relay has not taken, so far. */
    private val unanswered = LinkedHashSet<CallId>()
    private var inFlight: InFlight? = null

    private class InFlight(val callId: CallId, val job: Job, val answersRing: Boolean)

    init {
        scope.launch {
            for (effect in endEffects) {
                val answering = stopSending(effect.signal.callId)
                if (answering == null) {
                    deliver(effect)
                } else {
                    launch {
                        if (withTimeoutOrNull(ANSWER_WAIT_MS) { answering.join() } == null) answering.cancelAndJoin()
                        deliver(effect)
                    }
                }
            }
        }
        scope.launch {
            for (effect in otherEffects) {
                var outcome: RelayOutcome = RelayOutcome.Failed(CallFailure.UNAVAILABLE, mayHaveBeenQueued = true)
                val job = synchronized(lock) {
                    val callId = effect.signal.callId
                    // Behind a refused answer nothing goes either
                    if (callId in endedCalls || (!effect.answersRing && callId in unanswered)) return@synchronized null
                    launch {
                        outcome = send(effect)
                        if (effect.answersRing && outcome.mayHaveArrived) synchronized(lock) { unanswered.remove(callId) }
                    }.also { inFlight = InFlight(callId, it, effect.answersRing) }
                }
                if (job == null) {
                    reportFinally(effect, RelayOutcome.Failed(CallFailure.UNAVAILABLE, mayHaveBeenQueued = false))
                    continue
                }
                try {
                    job.join()
                } finally {
                    synchronized(lock) { if (inFlight?.job === job) inFlight = null }
                    reportFinally(effect, outcome)
                }
            }
        }
    }

    fun submit(effect: CallEffect.SendSignal) {
        if (effect.answersRing) synchronized(lock) { unanswered.remember(effect.signal.callId) }
        (if (effect.signal is CallSignal.End) endEffects else otherEffects).trySend(effect)
    }

    /** Drops what is queued for [callId] and cuts what is going out, but for the answer to its ring, which is returned. */
    private suspend fun stopSending(callId: CallId): Job? {
        val sending = synchronized(lock) {
            endedCalls.remember(callId)
            inFlight?.takeIf { it.callId == callId }
        }
        if (sending?.answersRing == true) return sending.job
        sending?.job?.cancelAndJoin()
        return null
    }

    private fun LinkedHashSet<CallId>.remember(callId: CallId) {
        remove(callId)
        add(callId)
        if (size > MAX_KEPT_CALLS) remove(first())
    }

    private val RelayOutcome.mayHaveArrived: Boolean get() = this !is RelayOutcome.Failed || mayHaveBeenQueued

    private suspend fun deliver(effect: CallEffect.SendSignal) {
        if (!effect.connected && synchronized(lock) { effect.signal.callId in unanswered }) {
            return reportFinally(effect, RelayOutcome.Failed(CallFailure.UNAVAILABLE, mayHaveBeenQueued = false))
        }
        var outcome: RelayOutcome = RelayOutcome.Failed(CallFailure.UNAVAILABLE, mayHaveBeenQueued = true)
        try {
            outcome = send(effect)
        } finally {
            reportFinally(effect, outcome)
        }
    }

    private suspend fun reportFinally(effect: CallEffect.SendSignal, outcome: RelayOutcome) = withContext(NonCancellable) { report(effect, outcome) }

    private companion object {
        /** How many calls each of the two sets remembers; a call is seldom ended twice in a row of this length. */
        const val MAX_KEPT_CALLS = 16

        /** An answer the relay takes is acknowledged well within this; one that is not holds no session any longer. */
        const val ANSWER_WAIT_MS = 5_000L
    }
}

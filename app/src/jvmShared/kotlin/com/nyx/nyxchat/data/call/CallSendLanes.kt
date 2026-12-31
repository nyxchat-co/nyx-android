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
 * The answer to a ring is not cut at once: its `end` waits [ANSWER_WAIT_MS] for the relay's word on it, beside the lane, and
 * goes unless the answer never left or was refused, so that a caller whose answer never got there is told nothing. An
 * answer may be with the relay from just before its request is written until the relay or the socket says it was not taken.
 * The `end` of a call that connected does not wait.
 *
 * Every submitted signal is reported exactly once: with its outcome, or as failed when it was cancelled or skipped.
 */
class CallSendLanes(
    scope: CoroutineScope,
    private val send: suspend (CallEffect.SendSignal, mayBeOut: (Boolean) -> Unit) -> RelayOutcome,
    private val report: suspend (CallEffect.SendSignal, RelayOutcome) -> Unit,
) {
    private val endEffects = Channel<CallEffect.SendSignal>(Channel.UNLIMITED)
    private val otherEffects = Channel<CallEffect.SendSignal>(Channel.UNLIMITED)

    private val lock = Any()
    private val endedCalls = LinkedHashSet<CallId>()

    /** Calls whose answer to the ring is not with the relay, as far as is known. */
    private val unanswered = LinkedHashSet<CallId>()

    /** Calls whose answer to the ring the relay has not acknowledged: nothing follows it until the call connected. */
    private val unacked = LinkedHashSet<CallId>()
    private var inFlight: InFlight? = null

    private class InFlight(val callId: CallId, val job: Job, val answersRing: Boolean)

    init {
        scope.launch {
            for (effect in endEffects) {
                val answering = stopSending(effect)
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
                    // Behind an answer that may not be there nothing goes either, but for the `end` of a hang-up
                    if (callId in endedCalls || (!effect.answersRing && !effect.connected && callId in unacked)) return@synchronized null
                    launch {
                        outcome = send(effect) { mayBeOut -> if (effect.answersRing) noteAnswer(callId, mayBeOut) }
                        if (effect.answersRing && outcome.mayHaveArrived) noteAnswer(callId, mayBeOut = true)
                        if (effect.answersRing && outcome == RelayOutcome.Acked) synchronized(lock) { unacked.remove(callId) }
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
        if (effect.answersRing) {
            synchronized(lock) {
                unanswered.remember(effect.signal.callId)
                unacked.remember(effect.signal.callId)
            }
        }
        (if (effect.signal is CallSignal.End) endEffects else otherEffects).trySend(effect)
    }

    /**
     * Drops what is queued for the call of [end] and cuts what is going out, but for the answer to its ring where the call
     * never connected: that one is returned, to be waited for.
     */
    private suspend fun stopSending(end: CallEffect.SendSignal): Job? {
        val callId = end.signal.callId
        val sending = synchronized(lock) {
            endedCalls.remember(callId)
            inFlight?.takeIf { it.callId == callId }
        }
        if (sending?.answersRing == true && !end.connected) return sending.job
        sending?.job?.cancelAndJoin()
        return null
    }

    private fun LinkedHashSet<CallId>.remember(callId: CallId) {
        remove(callId)
        add(callId)
        if (size > MAX_KEPT_CALLS) remove(first())
    }

    private fun noteAnswer(callId: CallId, mayBeOut: Boolean) {
        synchronized(lock) { if (mayBeOut) unanswered.remove(callId) else unanswered.remember(callId) }
    }

    private val RelayOutcome.mayHaveArrived: Boolean get() = this !is RelayOutcome.Failed || mayHaveBeenQueued

    private suspend fun deliver(effect: CallEffect.SendSignal) {
        if (!effect.connected && synchronized(lock) { effect.signal.callId in unanswered }) {
            return reportFinally(effect, RelayOutcome.Failed(CallFailure.UNAVAILABLE, mayHaveBeenQueued = false))
        }
        var outcome: RelayOutcome = RelayOutcome.Failed(CallFailure.UNAVAILABLE, mayHaveBeenQueued = true)
        try {
            outcome = send(effect) {}
        } finally {
            reportFinally(effect, outcome)
        }
    }

    private suspend fun reportFinally(effect: CallEffect.SendSignal, outcome: RelayOutcome) = withContext(NonCancellable) { report(effect, outcome) }

    private companion object {
        /** How many calls each of these sets remembers; a call is seldom ended twice in a row of this length. */
        const val MAX_KEPT_CALLS = 16

        /** An answer the relay takes is acknowledged well within this as a rule; a slower one holds no session any longer. */
        const val ANSWER_WAIT_MS = 5_000L
    }
}
